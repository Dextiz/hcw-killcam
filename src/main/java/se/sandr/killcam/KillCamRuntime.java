package se.sandr.killcam;

import static java.lang.Math.*;
import static javax.swing.SwingUtilities.invokeLater;
import static net.runelite.api.GameState.*;
import static se.sandr.killcam.KillCamConfig.*;
import static se.sandr.killcam.KillCamConfig.ReplaySound.*;
import static se.sandr.killcam.KillCamRuntime.ReplayMode.*;
import se.sandr.killcam.DeathConfirmation.Signal;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;
import javax.inject.Inject;
import javax.swing.JOptionPane;
import net.runelite.api.*;
import net.runelite.api.coords.*;
import net.runelite.api.events.*;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.SpriteID;
import se.sandr.killcam.SharingNotice.Prompt;
import se.sandr.killcam.cache.IndexType;
import net.runelite.client.audio.AudioPlayer;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.*;
import net.runelite.client.events.*;
import net.runelite.client.game.*;
import net.runelite.client.input.*;
import net.runelite.client.ui.*;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.*;
import net.runelite.api.widgets.Widget;
import okhttp3.*;
import static se.sandr.killcam.RecentDeaths.*;

final class KillCamRuntime{
static final String CONFIG_GROUP="hcwkillcam";
private static final HttpUrl LIVE_RELAY=KillCamRuntime.class.getResource("/hcw-live-relay")==null
  ?null:HttpUrl.get("https://hcw.sandr.se/api/killcam/events");
private static final boolean ONLINE=LIVE_RELAY!=null;
private static final String PROMPT_KEY=ONLINE?"replayModePromptSeen":"localModePromptSeen";
private static final String POSITION_KEY="replayLocation",CAMERA_KEY="cameraIconLocation",FILE_KEY="customReplaySoundFile";
@Inject private Client client;
@Inject private ClientThread game;
@Inject private KillCamConfig config;
@Inject private ConfigManager settings;
@Inject private EventBus events;
@Inject private OkHttpClient http;
@Inject private AudioPlayer audioPlayer;
@Inject private SpriteManager sprites;
@Inject private ChatIconManager chatIcons;
private int chatGap=-1;
@Inject private ItemManager items;
@Inject private LocalBankValue bankValue;
private final AtomicBoolean resetBank=new AtomicBoolean();
@Inject private Rankings hiscores;
@Inject private ClientToolbar toolbar;
@Inject private OverlayManager overlays;
@Inject private KeyManager keys;
@Inject private MouseManager mouse;
private volatile Engine engine;
private volatile PlayerWindow window;
private volatile CustomReplaySound customSound;
private volatile Object soundChoice;
private NavigationButton historyButton;
private volatile HistoryPanel history;
private Library favorites;
enum ReplayMode{ LOCAL,SHARE,VIEWER_ONLY }
private volatile ReplayMode replayMode=LOCAL;
private volatile ReplayChat replayChat=new ReplayChat();
private boolean writingReplayMode;
private volatile Audience audience=Audience.ALL;
private NPC opponent;
private Sample previous;
private CacheRequest.Look lastLook;
private final CrowdCapture crowd=new CrowdCapture(this::recordProjectile);
private final LootCapture loot=new LootCapture();
private final LocalPk pkClips=new LocalPk();
private final ArenaCapture arena=new ArenaCapture();
private final IronLoss iron=new IronLoss();
private Camera camera;
private Levels.State skills;
private boolean skillUpdate=true;
private final Capture pov=new Capture(crowd);
private final Effects.Output gameEffects=new Effects.Output();

private final DeathConfirmation loss=new DeathConfirmation();
private final Queue<Runnable>captureAcks=new ConcurrentLinkedQueue<>();
private volatile long captureModeReady,modeChange;
// Last HCW identity, valid only across brief map loads.
private String lastName;
private int lastWorld,lastRevision;
private long lastSeen,zeroAt=-1;
private boolean loadDeath;
private long lastPulse,nextMotion,nextArena,nextOpponentSearch,refreshAt,warnAt;

static long now(){ return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());}

private boolean hardcore(){ return client.getWorldType().contains(WorldType.HARDCORE_MAIN);}

private boolean loggedIn(){ return client.getGameState()==LOGGED_IN;}

private static boolean blank(String name){ return name==null||name.isBlank();}
private static String nameOf(Player player){ return player==null?null:player.getName();}

private Player local(){ return client.getLocalPlayer();}
private int revision(){ return client.getRevision();}
private int world(){ return client.getWorld();}
private int cycle(){ return client.getGameCycle();}
private int hp(){ return client.getBoostedSkillLevel(Skill.HITPOINTS);}

private String setting(String key){ return settings.getConfiguration(CONFIG_GROUP,key);}

private void save(String key,Object value){ settings.setConfiguration(CONFIG_GROUP,key,value);}

private Point position(String key){ return settings.getConfiguration(CONFIG_GROUP,key,Point.class);}

private void savePosition(String key,Point value){
 if(value==null) settings.unsetConfiguration(CONFIG_GROUP,key);
 else save(key,value);
}

public synchronized void start(PluginDirectory pluginDirectory){
 migratePreferences();
 String sound=setting(SOUND_KEY);
 boolean custom=setting(FILE_KEY)!=null;
 if("CHOOSE_FILE".equals(sound) || CUSTOM_FILE.name().equals(sound) && !custom)
   save(SOUND_KEY,custom?CUSTOM_FILE:YOU_ARE_DEAD);
 favorites=new Library(pluginDirectory);
 customSound=new CustomReplaySound(pluginDirectory,audioPlayer);
 new ReplaySession().install();
 restoreReplayMode(true);
}

private final class ReplaySession implements Engine.Listener{
 final PlayerWindow viewer=new PlayerWindow(
     ()->client.isStretchedEnabled()?client.getRealDimensions()
        :new Dimension(client.getCanvasWidth(),client.getCanvasHeight()),
     position(POSITION_KEY),location->{ if(current()) savePosition(POSITION_KEY,location);},
     area->{ if(current()) save(AREA_KEY,area);},this::control);
 final Engine worker=new Engine(this);

 void install(){
   worker.inbox.moderate(setting("removedReplayIds"));
   window=viewer;
   viewer.onVolume(level->{
     if(!current()) return;
     if(level>0&&level!=config.replayVolume()) save(VOLUME_KEY,level);
     if((level>0)!=config.replayGameSounds()) save(GAME_SOUNDS,level>0);
   });
   viewer.onViewed(id->withHistory(viewer,panel->panel.viewed(id)));
   overlays.add(viewer);
   keys.registerKeyListener(viewer);
   mouse.registerMouseListener(viewer); mouse.registerMouseWheelListener(viewer);
   mouse.registerMouseListener(pov); mouse.registerMouseWheelListener(pov);
   engine=worker;
   camera=new Camera(worker.inbox,worker::playRecentDeath,position(CAMERA_KEY),
       position->{ if(current()) savePosition(CAMERA_KEY,position);});
   audience=Audience.ALL;
   configure(viewer,worker);
   worker.setClientRevision(0);
   game.invokeLater(()->{
     if(!current()) return;
     if(chatGap<0) chatGap=chatIcons.registerChatIcon(new BufferedImage(2,1,BufferedImage.TYPE_INT_ARGB));
     viewer.setFixed(!client.isResized());
     if(loggedIn()){
       worker.regularWorld(!hardcore()); worker.setClientRevision(revision());
     }
   });
   var store=favorites;
   invokeLater(()->attachPanel(store));
 }

 private void attachPanel(Library store){
   if(!current()) return;
   var panel=new HistoryPanel(worker,store,this::preview);
   restoreLayout(panel);
   panel.addHierarchyListener(e->{
     if(panel.isShowing()) invokeLater(()->{
       if(!current()||!panel.isShowing()||flag("news21")) return;
       SharingNotice.news(panel);
       save("news21",true);
     });
   });
   panel.previews.addItemListener(e->save("replayPreviews",panel.previews.isSelected()));
   panel.compact.addItemListener(e->save("compactReplays",panel.compact.isSelected()));
   var icons=EnumSet.copyOf(ReplayChat.BADGES.values());
   icons.add(IconID.SKULL);
   for(var icon:icons) sprites.getSpriteAsync(SpriteID.MOD_ICONS,icon.getIndex(),
       image->invokeLater(()->panel.setBadge(icon,image)));
   sprites.getSpriteAsync(SpriteID.MOD_ICONS,ReplayChat.SWORDS,image->invokeLater(()->panel.setSwords(image)));
   var coins=items.getImage(ItemID.COINS,10_000,false);
   if(coins!=null) coins.onLoaded(()->invokeLater(()->panel.setCoinIcon(coins)));
   if(ONLINE) panel.offerModes(()->chooseFromHistory(worker,SHARE),()->chooseFromHistory(worker,VIEWER_ONLY));
   var button=NavigationButton.builder().tooltip(KillCamPlugin.NAME)
       .icon(ImageUtil.resizeImage(ImageUtil.loadImageResource(KillCamRuntime.class,"history-icon.png"),24,24))
       .panel(panel).priority(8).build();
   synchronized(KillCamRuntime.this){
     if(!current()){
       panel.close();
       return;
     }
     history=panel; historyButton=button;
   }
   toolbar.addNavigation(button);
 }

 @Override public void withRevision(IntConsumer action){
   long account=worker.account();
   game.invokeLater(()->{
     if(!current()||account!=worker.account()) return;
     if(loggedIn()) action.accept(revision());
     else withHistory(viewer,HistoryPanel::playbackUnavailable);
   });
 }

 private boolean current(){ return window==viewer;}

 private void control(int id,char op,int a,int b){ if(current()) worker.control(id,op,a,b);}

 private void inGame(Runnable action){
   var epoch=worker.captureEpoch();
   game.invokeLater(()->{
     if(current()&&epoch.current()&&loggedIn()) action.run();
   });
 }

 private void inHistory(Consumer<HistoryPanel>action){
   var epoch=worker.captureEpoch();
   withHistory(viewer,panel->{ if(epoch.current()) action.accept(panel);});
 }

 @Override public ReplayStyle replayStyle(){ return config.replayStyle();}
 @Override public boolean loopReplays(){ return config.loopReplays();}

 private CompletableFuture<ReplayScene>preview(ReplayClip clip,BooleanSupplier wanted){
   var result=new CompletableFuture<ReplayScene>();
   var scene=new ReplayScene(clip);
   var job=new AssetJob(client,sprites,clip,12L<<20,clip.previewTime());
   game.invokeLater(()->{
     if(!current()||!wanted.getAsBoolean()||!loggedIn()) return result.cancel(false);
     clip.revision=revision();
     try{
       if(!job.advance(items)) return false;
     } catch(OutOfMemoryError error){
       worker.allocationFailed();
       return result.cancel(false);
     }
     scene.world=job.world;
     return result.complete(scene);
   });
   return result;
 }

 @Override public void loadAssets(Engine.Assets assets){
   var job=new AssetJob(client,sprites,assets.clip,assets.budget,-1);
   game.invokeLater(()->{
     if(!current()||!assets.active()) return true;
     try{
       return job.advance(items)&&assets.ready(job.world);
     }
     catch(OutOfMemoryError error){ return assets.exhausted();}
   });
 }

 @Override public void open(int id,ReplayClip clip){ prepare(viewer.open(id,clip));}

 @Override public void perspective(int id,ReplayClip clip){ prepare(viewer.perspective(id,clip));}

 @Override public void findPerspective(Engine.ArchiveLookup lookup){
   inHistory(panel->panel.findPerspective(lookup));
 }

 private void prepare(PlayerWindow.Track view){
   if(view==null) return;
   game.invokeLater(()->{
     if(!current()) return;
     HudPaint.loadFonts(client);
     var stats=view.clip.stats;
     if(stats!=null) viewer.setProfile(view,Stats.icon(sprites,stats.skill),Stats.icon(sprites,stats.boss));
     var coins=items.getImage(ItemID.COINS,10_000,false);
     coins.onLoaded(()->viewer.setCoinIcon(view,coins));
     game.invokeLater(()->!current()||viewer.loadItems(view,sprites,items,client));
   });
 }

 @Override public void frame(Rasterizer source){ viewer.frame(source);}
 @Override public int viewWidth(){ return viewer.viewWidth();}
 @Override public void end(){ viewer.end();}

 private BooleanSupplier sessionGuard(){
   var epoch=worker.captureEpoch();
   return ()->current()&&engine==worker&&epoch.current();
 }

 @Override public void death(){
   if(!current()||!soundEnabled(config)) return;
   var valid=sessionGuard();
   int volume=max(0,min(100,config.soundVolume()));
   if(volume==0) return;
   var selection=config.replaySound();
   if(selection==YOU_ARE_DEAD||selection==CUSTOM_FILE){
     var custom=customSound;
     if(custom!=null&&valid.getAsBoolean())
       custom.play(selection==YOU_ARE_DEAD?CustomReplaySound.JINGLE:setting(FILE_KEY),volume);
     return;
   }
   int sound=selection.id;
   if(sound<0) return;
   int gameVolume=max(1,round(SoundEffectVolume.HIGH*volume/100f));
   long deadline=now()+3000;
   game.invokeLater(()->{
     if(!valid.getAsBoolean()||now()>=deadline||!soundEnabled(config)
        ||selection!=config.replaySound()) return true;
     var archive=client.getIndex(IndexType.SOUNDEFFECTS);
     if(archive==null||archive.loadData(sound,0)==null) return false;
     gameEffects.alert(client,sound,gameVolume);
     return true;
   });
 }

 @Override public void historyChanged(){ withHistory(viewer,HistoryPanel::localChanged);}
 @Override public void moderated(String ids){ if(current()) save("removedReplayIds",ids);}

 @Override public void received(Death entry){ inHistory(panel->panel.received(entry));}

 @Override public void newDeath(Death entry){
   inGame(()->{
     if(config.replayAnnouncements()) replayChat.ready(client,entry,chatIcons.chatIconIndex(chatGap));
   });
 }

 @Override public void dual(UUID first,UUID second){
   inGame(()->replayChat.dual(client,first,second));
 }

 @Override public void announcement(HcwNotice notice){
   inGame(()->{
     if(config.hcwAnnouncements()&&!hardcore())
       replayChat.announcement(client,notice,now());
   });
 }

 @Override public CompletableFuture<Stats>atDeath(String name){
   return hiscores.atDeath(name,current()&&ONLINE&&replayMode==SHARE);
 }

 @Override public CompletableFuture<Boolean>acceptsDeath(String player,int total){
   var valid=sessionGuard();
   return CompletableFuture.supplyAsync(()->{
     int minimum=config.minimumTotalLevel();
     return valid.getAsBoolean()&&loggedIn()
         && matchesDeathAudience(player) &&(minimum<=0 || total>=minimum);
   },checks).completeOnTimeout(false,12,TimeUnit.SECONDS);
 }

 @Override public void ownDeathSaved(){ inHistory(HistoryPanel::ownDeathSaved);}

 @Override public void deliveryChanged(){ inHistory(HistoryPanel::localChanged);}

 @Override public void notice(String notice){
   inGame(()->client.addChatMessage(ChatMessageType.GAMEMESSAGE,"",notice,null));
 }
}

private void withHistory(PlayerWindow viewer,Consumer<HistoryPanel>action){
 invokeLater(()->{
   var target=history;
   if(viewer!=null&&window==viewer&&target!=null) action.accept(target);
 });
}

private final Executor checks=new Executor(){
 private List<Runnable>jobs=new ArrayList<>();

 @Override public synchronized void execute(Runnable job){
   jobs.add(job);
   if(jobs.size()!=1) return;
   try{ game.invokeLater(this::drain);}
   catch(RuntimeException|Error failure){
     jobs.clear();
     throw failure;
   }
 }

 private void drain(){
   List<Runnable>pending;
   synchronized(this){
     pending=jobs;
     jobs=new ArrayList<>();
   }
   pending.forEach(Runnable::run);
 }
};

private boolean matchesDeathAudience(String player){
 var current=audience;
 if(current==Audience.ALL) return true;
 if(current.friends&&client.isFriended(player,false)) return true;
 var clan=current.clan?client.getClanSettings():null;
 return clan!=null&&clan.findMember(player)!=null;
}

private boolean flag(String key){ return Boolean.parseBoolean(setting(key));}

private void migratePreferences(){
 String style=setting(STYLE_KEY);
 if("REPLAY_3D_ONLY".equals(style)) save(STYLE_KEY,ReplayStyle.REPLAY_3D_FIRST);
 else if("BOTH".equals(style)||"REAL_VIEW_ONLY".equals(style)) save(STYLE_KEY,ReplayStyle.REAL_FIRST);
 if(!flag("normalWorldsMigrated20")){
   if(config.normalWorlds()==NormalWorlds.OFF&&flag("watchNormal")){
     boolean solo=flag("watchHcim"),group=flag("watchHcgim");
     if(solo || group) save(WORLDS_KEY,solo && group?NormalWorlds.BOTH
        :solo?NormalWorlds.HCIM:NormalWorlds.HCGIM);
   }
   save("normalWorldsMigrated20",true);
 }
 if(flag("displayMigrated")) return;
 if(setting(DISPLAY_KEY)==null){
   boolean popup=flag("autoPlayDeathsOptIn")&&!flag("pauseAutomaticReplays");
   if(popup) save(DISPLAY_KEY,Display.POPUP);
   else if(setting("cameraNotifications")!=null) save(DISPLAY_KEY,flag("cameraNotifications")?Display.CAMERA:Display.NONE);
 }
 if(config.audience()==Audience.ALL)
   save(AUDIENCE_KEY,Audience.from(flag("friendsDeaths"),flag("clanDeaths")));
 save("displayMigrated",true);
}

private void updateDisplay(PlayerWindow viewer,Engine worker){
 Display mode=config.display();
 worker.display(mode);
 if(camera!=null) viewer.camera(camera,mode==Display.CAMERA);
 stopSound();
}

private void stopSound(){
 var sound=customSound;
 if(sound!=null) sound.stop();
}

private void updateFilters(Engine worker){
 Audience previous=audience;
 audience=config.audience();
 if(audience!=previous) worker.audience(audience==Audience.ALL?null:Set.of());
 int sources=(config.watchHcw()?ReplayDetails.HCW:0)|config.normalWorlds().sources;
 worker.filters(sources,config.minimumTotalLevel());
 game.invokeLater(()->{
   if(worker==engine) refreshAudience(worker);
 });
}

private void refreshAudience(Engine worker){
 Audience selected=audience;
 if(selected==Audience.ALL){
   worker.audience(null);
   return;
 }
 refreshAt=now()+15000;
 var players=new HashSet<String>();
 if(loggedIn()){
   var friends=selected.friends?client.getFriendContainer():null;
   if(friends!=null) for(var friend:friends.getMembers())
     if(friend!=null&&friend.getName()!=null) players.add(playerKey(friend.getName()));
   var clan=selected.clan?client.getClanSettings():null;
   if(clan!=null) for(var member:clan.getMembers())
     if(member.getName()!=null) players.add(playerKey(member.getName()));
 }
 if(selected==audience&&worker==engine&&worker.audience(players)) filtersChanged();
}

private synchronized void restoreReplayMode(boolean startup){
 if(window==null) return;
 ++modeChange;
 boolean share=config.shareDeathReplays(),watching=config.viewerOnly();
 boolean accepted=flag(SharingNotice.acceptanceKey(ONLINE));
 var saved=watching?VIEWER_ONLY:share&&accepted?SHARE:LOCAL;
 applyReplayMode(saved);
 if(saved==LOCAL && ONLINE &&(share || startup || !flag(PROMPT_KEY))) askMode(SHARE,true);
}

private synchronized void chooseFromHistory(Engine worker,ReplayMode choice){
 if(worker!=engine||window==null||!ONLINE||replayMode!=LOCAL) return;
 ++modeChange;
 if(choice==VIEWER_ONLY) acceptMode(choice);
 else askMode(choice,false);
}

private void askMode(ReplayMode requested,boolean initial){
 var viewer=window;
 long ticket=modeChange;
 invokeLater(()->{
   if(ticket!=modeChange||viewer!=window) return;
   boolean watching=requested==VIEWER_ONLY;
   var prompt=watching?Prompt.viewerOnly():new Prompt(initial,ONLINE);
   boolean accepted=prompt.show(client.getCanvas(),watching?"Viewer only":ONLINE?KillCamPlugin.NAME:"Local replay test");
   synchronized(KillCamRuntime.this){
     if(ticket==modeChange && viewer==window &&(initial || accepted)) acceptMode(accepted?requested:LOCAL);
   }
 });
}

private void acceptMode(ReplayMode mode){
 ++modeChange;
 recordChoice(mode==SHARE);
 save(PROMPT_KEY,true);
 applyReplayMode(mode);
}

private void recordChoice(boolean accepted){
 save("realViewAndHcwNotices200Accepted",false);
 save(SharingNotice.acceptanceKey(true),ONLINE&&accepted);
 if(!ONLINE) save(SharingNotice.acceptanceKey(false),accepted);
}

private void applyReplayMode(ReplayMode mode){
 boolean share=mode==SHARE,watch=mode==VIEWER_ONLY;
 replayMode=mode;
 hiscores.cancel();
 var worker=engine;
 if(worker!=null){
   captureModeReady=-1;
   worker.setRelayMode(http,mode==LOCAL?null:LIVE_RELAY,share,favorites);
   long generation=worker.captureEpoch().mode;
   filtersChanged();
   game.invokeLater(()->{
     if(engine==worker&&replayMode==mode&&generation==worker.captureEpoch().mode){
       resetLife();
       if(watch) bankValue.stop();
       else if(share&&ONLINE) bankValue.refreshIfNeeded();
       else bankValue.cancelRefresh();
       captureModeReady=generation;
     }
   });
 }
 syncModeSettings();
}

private void syncModeSettings(){
 boolean share=replayMode==SHARE,watch=replayMode==VIEWER_ONLY;
 writingReplayMode=true;
 boolean refresh=config.shareDeathReplays()!=share||config.viewerOnly()!=watch;
 try{
   if(config.shareDeathReplays()!=share) save(SHARING_KEY,share);
   if(config.viewerOnly()!=watch) save(VIEWER_ONLY_KEY,watch);
 } finally{
   writingReplayMode=false;
 }
 if(refresh) invokeLater(()->events.post(new ExternalPluginsChanged()));
}

private synchronized void onReplayModeToggle(String key,String value){
 if(writingReplayMode||engine==null) return;
 var changed=SHARING_KEY.equals(key)?SHARE:VIEWER_ONLY;
 boolean enabled=Boolean.parseBoolean(value);
 if(enabled==(changed==replayMode)) return;
 var requested=enabled?changed:LOCAL;
 ++modeChange;
 if(requested==SHARE || requested==VIEWER_ONLY && replayMode==LOCAL && ONLINE){
   syncModeSettings();
   askMode(requested,false);
   return;
 }
 if(replayMode==SHARE) recordChoice(false);
 applyReplayMode(requested);
 save(PROMPT_KEY,true);
}

private void configure(PlayerWindow viewer,Engine worker){
 updateChatLinks();
 viewer.groundItems(flag("hideGroundItems"),hidden->{ if(viewer==window) save("hideGroundItems",hidden);});
 viewer.setReplayArea(config.replayArea());
 viewer.setReplayVolume(config.replayGameSounds(),config.replayVolume());
 updateDisplay(viewer,worker);
 updateFilters(worker);
 worker.notices(config.hcwAnnouncements());
}

private void updateChatLinks(){
 game.invokeLater(()->replayChat.rightClick(client,config.rightClickChat()));
}

private void restoreLayout(HistoryPanel panel){
 bindBuffer(panel);
 panel.previews.setSelected(flag("replayPreviews"));
 panel.compact.setSelected(!panel.previews.isSelected()&&flag("compactReplays"));
}

@Subscribe public void onRuneScapeProfileChanged(RuneScapeProfileChanged event){
 var worker=engine;
 if(worker!=null) worker.bufferSeconds=0;
 withHistory(window,this::bindBuffer);
}

private void bindBuffer(HistoryPanel panel){
 var worker=engine;
 if(worker==null) return;
 var profile=settings.getRSProfileKey();
 String key="localBuffer";
 Integer value=profile==null?null:settings.getRSProfileConfiguration(CONFIG_GROUP,key,Integer.class);
 worker.bufferSeconds=HistoryPanel.bufferValue(value);
 panel.bufferSeconds(worker.bufferSeconds,profile==null?null:seconds->{
   if(engine!=worker||!profile.equals(settings.getRSProfileKey())) return;
   worker.bufferSeconds=seconds;
   settings.setRSProfileConfiguration(CONFIG_GROUP,key,seconds);
 });
}

@Subscribe public void onProfileChanged(ProfileChanged e){
 soundChoice=null;
 resetBank.set(true);
 game.invokeLater(this::discardOldBank);
 migratePreferences();
 var viewer=window;
 var worker=engine;
 if(viewer==null||worker==null) return;
 configure(viewer,worker);
 viewer.restoreCameraLocation(position(CAMERA_KEY));
 withHistory(viewer,panel->{ restoreLayout(panel); panel.localChanged();});
 game.invokeLater(replayChat::stopAnnouncements);
 restoreReplayMode(false);
}

@FunctionalInterface
interface PluginDirectory{
 Filepath get() throws java.io.IOException;
}

synchronized void stop(){
 var viewer=window;
 window=null;
 replayChat=new ReplayChat();
 hiscores.cancel();
 var previous=engine;
 engine=null;
 if(previous!=null) previous.close();
 var sound=customSound;
 customSound=null; soundChoice=null;
 if(sound!=null) sound.close();
 if(viewer!=null){
   viewer.close();
   keys.unregisterKeyListener(viewer);
   mouse.unregisterMouseListener(viewer);
   mouse.unregisterMouseWheelListener(viewer);
   mouse.unregisterMouseListener(pov); mouse.unregisterMouseWheelListener(pov);
   pov.reset();
   overlays.remove(viewer);
 }
 var button=historyButton;
 var panel=history;
 historyButton=null; history=null;
 invokeLater(()->{
   if(button!=null) toolbar.removeNavigation(button);
   if(panel!=null) panel.close();
 });
 resetBank.set(true);
 game.invokeLater(()->{
   discardOldBank();
   if(engine==null) resetLife();
 });
}

private void filtersChanged(){ withHistory(window,HistoryPanel::refreshArchive);}

private void discardOldBank(){ if(resetBank.getAndSet(false)) bankValue.stop();}

private void resetLife(){
 pkClips.clear();
 clearCapture(false);
 loss.reset(); iron.reset();
}

private void resetScene(){
 crowd.reset(); arena.reset();
 loot.reset();
}

private void clearCapture(boolean loading){
 if(!loading){
   captureAcks.clear(); warnAt=0;
   pov.reset(); lastName=null;
   zeroAt=-1; loadDeath=false;
 }
 skills=null; skillUpdate=true;
 crowd.projectiles.reset();
 resetScene();
 opponent=null; previous=null;
 lastLook=null;
}

static boolean soundEnabled(KillCamConfig config){
 return config.display()!=Display.NONE&&config.soundVolume()>0
    &&config.replaySound()!=OFF;
}

private void chooseSoundFile(PlayerWindow target,String previous){
 Object choice=soundChoice=new Object();
 BooleanSupplier current=()->soundChoice==choice&&window==target
    &&config.replaySound()==CUSTOM_FILE;
 invokeLater(()->{
   var sound=customSound;
   if(sound==null||!current.getAsBoolean()) return;
   String fallback=previous==null||"CHOOSE_FILE".equals(previous)
      ?YOU_ARE_DEAD.name():previous;
   var files=new Filepath.Chooser()
       .setIsOpen().setAcceptsFiles().setDialogTitle("Choose replay sound")
       .addExtensionFilter("Audio files (WAV, AIFF, AU)","wav","wave","aiff","aif","au")
       .showDialog(client.getCanvas());
   if(!current.getAsBoolean()) return;
   if(files==null||files.isEmpty()){
     save(SOUND_KEY,fallback);
     return;
   }
   sound.importFile(files.get(0)).whenComplete((saved,error)->invokeLater(()->{
     if(!current.getAsBoolean()) return;
     if(error==null){
       save(FILE_KEY,saved);
     } else {
       save(SOUND_KEY,fallback);
       JOptionPane.showMessageDialog(client.getCanvas(),"Choose a readable WAV, AIFF or AU sound file up to 2 MB.",
           KillCamPlugin.NAME,JOptionPane.WARNING_MESSAGE);
     }
   }));
 });
}

@Subscribe public void onConfigChanged(ConfigChanged e){
 if(!CONFIG_GROUP.equals(e.getGroup())) return;
 var viewer=window;
 var worker=engine;
 if(viewer==null||e.getKey()==null) return;
 switch(e.getKey()){
   case RIGHT_CLICK_CHAT: updateChatLinks(); return;
   case ANNOUNCEMENTS_KEY:
     boolean enabled=config.hcwAnnouncements();
     if(worker!=null) worker.notices(enabled);
     if(!enabled) game.invokeLater(replayChat::stopAnnouncements);
     return;
   case "watchHcw":
   case WORLDS_KEY:
   case MIN_TOTAL:
   case AUDIENCE_KEY:
     if(worker!=null) updateFilters(worker);
     filtersChanged();
     return;
   case AREA_KEY: viewer.setReplayArea(config.replayArea()); return;
   case GAME_SOUNDS:
   case VOLUME_KEY: viewer.setReplayVolume(config.replayGameSounds(),config.replayVolume()); return;
   case CAMERA_KEY: viewer.restoreCameraLocation(position(CAMERA_KEY)); return;
   case DISPLAY_KEY:
     if(worker!=null) updateDisplay(viewer,worker);
     return;
   case SOUND_KEY:
     soundChoice=null;
     stopSound();
     if(CUSTOM_FILE.name().equals(e.getNewValue())) chooseSoundFile(viewer,e.getOldValue());
     return;
   case SOUND_VOLUME_KEY:
     if(config.soundVolume()==0) stopSound();
     return;
   case SHARING_KEY:
   case VIEWER_ONLY_KEY: onReplayModeToggle(e.getKey(),e.getNewValue());
 }
}

@Subscribe public void onResizeableChanged(ResizeableChanged event){
 var viewer=window;
 if(viewer!=null) viewer.setFixed(!event.isResized());
}

@Subscribe public void onItemContainerChanged(ItemContainerChanged event){
 int id=event.getContainerId();
 if(id==InventoryID.WORN) lastLook=null;
 if(id==InventoryID.INV||id==InventoryID.WORN) pov.itemsChanged();
 if(id!=InventoryID.BANK||replayMode==VIEWER_ONLY||!loggedIn()||!hardcore()) return;
 String name=nameOf(local());
 if(name==null) return;
 discardOldBank();
 bankValue.remember(name,event.getItemContainer(),replayMode==SHARE&&ONLINE);
}

@Subscribe public void onPostMenuSort(PostMenuSort event){ chatAction(false);}

@Subscribe public void onMenuOpened(MenuOpened event){ chatAction(true);}

private static boolean contains(Widget chat,int x,int y){
 return chat!=null&&!chat.isHidden()&&chat.getBounds().contains(x,y);
}

private void chatAction(boolean opened){
 var worker=engine;
 if(worker==null || !opened &&(replayChat.rightClick || !worker.hasRecentDeaths())) return;
 Widget chat=client.getWidget(InterfaceID.Chatbox.SCROLLAREA);
 var mouse=client.getMouseCanvasPosition();
 int x=mouse.getX(),y=mouse.getY();
 boolean split=!contains(chat,x,y);
 if(split){
   if(!opened||worker.codes()==null) return;
   chat=client.getWidget(InterfaceID.PmChat.CONTAINER);
   if(!contains(chat,x,y)) return;
 }
 var parts=split?chat.getDynamicChildren():chat.getChildren();
 if(split && (parts==null || parts.length==0)) parts=chat.getStaticChildren();
 if(parts==null) return;
 if(opened&&worker.codes()!=null){
   String key=null;
   for(var part:parts){
     if(part==null||part.isHidden()) continue;
     var bounds=part.getBounds();
     if(y<bounds.y||y>=bounds.y+bounds.height) continue;
     String text=part.getText(),found=text==null?null:HistoryPanel.code(text);
     if(found==null) continue;
     if(split&&part.getFont()!=null&&x-bounds.x>=part.getFont().getTextWidth(text)) continue;
     if(key!=null&&!key.equals(found)) return;
     key=found;
   }
   if(key!=null){
     String code=key;
     playAction(false,"Import Replay",()->withHistory(window,panel->{ if(engine==worker) panel.importCode(code);}));
     return;
   }
 }
 if(split) return;
 for(int i=0;i<parts.length;i+=4){
   Widget first=parts[i],second=i+1<parts.length?parts[i+1]:null;
   boolean hasBody=second!=null&&!second.isHidden();
   Widget line=hasBody?second:first;
   if(line==null ||(!hasBody && line.isHidden()) || !line.getBounds().contains(x,y)) continue;
   String text=line.getText();
   if(replayChat.rightClick!=opened||!worker.hasRecentDeaths()
       || hasBody && first!=null && !first.isHidden() && !DeathBroadcast.plain(first.getText()).isBlank()) return;
   if(text==null ||(!text.contains("to play")&&!text.contains("killed"))) return;
   var linked=replayChat.match(text,now());
   if(linked!=null){
     playAction(worker,linked,!opened);
     return;
   }
   var death=DeathBroadcast.matching(client,text,worker);
   if(death!=null) playAction(worker,death.id,!opened&&config.display()==Display.CAMERA);
   return;
 }
}

private void playAction(Engine worker,UUID id,boolean manual){
 playAction(manual,"Play Kill Cam",()->{ if(engine==worker) worker.playRecentDeath(id);});
}

private void playAction(boolean manual,String option,Runnable play){
 Menu menu=client.getMenu();
 int index=-1;
 if(!manual){
   var entries=menu.getMenuEntries();
   if(Arrays.stream(entries).anyMatch(entry->entry.getType()!=MenuAction.CANCEL))
     index=min(1,entries.length-1);
 }
 menu.createMenuEntry(index).setOption(option).setType(MenuAction.RUNELITE).setForceLeftClick(manual)
     .onClick(entry->play.run());
}

private Player subject(){ return subject(local());}

private Player subject(Player player){
 var worker=engine;
 return worker!=null&&captureModeReady==worker.captureEpoch().mode&&loggedIn()?player:null;
}

@Subscribe public void onCommandExecuted(CommandExecuted event){
 var worker=engine;
 if(worker==null||!loggedIn()) return;
 String name=nameOf(local());
 if(name!=null&&"deathreplay".equalsIgnoreCase(event.getCommand()))
   worker.playLatestDeath(replayMode==LOCAL?name:null,revision());
}

// A projection replaces fields on the copied row. Nested observations
// and their arrays are shared read-only, as in the rolling history.
static abstract class Copyable<T extends Copyable<T>> implements Cloneable{
 @SuppressWarnings("unchecked")
 final T copy(){
   try{ return (T) super.clone();}
   catch(CloneNotSupportedException impossible){ throw new AssertionError(impossible);}
 }
}

static class ActorData extends Copyable<ActorData>{
 int x,y,yaw,seq,frame;
 int healthBar=-1;
 int barDelay,previousBar;
 MotionData motion;
 Precision.Spot[] spots;

 int barAt(int elapsed){ return elapsed<barDelay?previousBar:healthBar;}

 ActorData withBar(int fill,int delay,int before){
   var a=copy();
   a.healthBar=fill; a.barDelay=delay;
   a.previousBar=before;
   return a;
 }

 static ActorData from(Actor a,WorldPoint server,WorldView view){
   var d=new ActorData();
   var point=a.getLocalLocation();
   WorldPoint p=renderedTile(server,point,view);
   d.x=p.getX(); d.y=p.getY();
   d.yaw=a.getCurrentOrientation()&2047;
   int seq=a.getAnimation();
   boolean action=seq>=0;
   d.seq=action?seq:a.getPoseAnimation();
   d.frame=max(0,action?a.getAnimationFrame():a.getPoseAnimationFrame());
   if(point!=null&&view!=null){
     int movement=action?a.getPoseAnimation():-1;
     if(action&&movement==a.getIdlePoseAnimation()) movement=-1;
     int mask=Perspective.LOCAL_TILE_SIZE-1;
     d.motion=new MotionData(point.getX()&mask,point.getY()&mask,movement,
         movement<0?0:max(0,a.getPoseAnimationFrame()),action);
   }
   return d;
 }

 boolean changedFrom(ActorData previous){
   return !near(previous,0)||seq!=previous.seq||yaw!=previous.yaw
      ||frame!=previous.frame||!Objects.equals(motion,previous.motion);
 }

 boolean near(ActorData b,int limit){ return b!=null&&abs(x-b.x)<=limit&&abs(y-b.y)<=limit;}
}

@lombok.RequiredArgsConstructor
@lombok.EqualsAndHashCode
static final class MotionData{
 final int x,y,movement,frame;
 final boolean action;
}

static WorldPoint renderedTile(Actor actor){
 return renderedTile(actor.getWorldLocation(),actor.getLocalLocation(),actor.getWorldView());
}

private static WorldPoint renderedTile(WorldPoint server,LocalPoint point,WorldView view){
 return point==null||view==null
    ?server
    :WorldPoint.fromLocal(view,point.getX(),point.getY(),server.getPlane());
}

static int resolvedNpcModel(NPC npc){
 var base=npc.getComposition();
 if(base==null||base.getConfigs()==null) return npc.getId();
 var current=npc.getTransformedComposition();
 return current==null?-1:current.getId();
}

static class NpcData extends Copyable<NpcData>{
 int id,hp,scale,index=-1,actorKey=-1;
 ActorData actor;
}

@lombok.AllArgsConstructor
@lombok.NoArgsConstructor
static class ShotData{
 int id,dx,dy,delay,duration;
 boolean outgoing;
}

static class State extends Copyable<State>{
 int hitTarget=-1;
 ActorData actor;
 NpcData npc;
 int[] camera;
 int hp,max_hp;
 int[] hit;
 ShotData shot;
 boolean visible=true;

 State quiet(boolean visible){
   var pose=copy();
   pose.visible=visible; pose.hit=null;
   pose.hitTarget=-1; pose.shot=null;
   return pose;
 }

 State dead(boolean visible){
   var pose=copy();
   pose.hp=0; pose.visible=visible;
   return pose;
 }
}

static class Sample extends Copyable<Sample>{
 Map<Object,Integer> groups;
 boolean minigame;
 long time=Long.MIN_VALUE;
 boolean sceneCut;

 boolean marker(){ return death||fallenOpponent!=null;}
 boolean combat(){ return crowdShot!=null||state.hit!=null||state.shot!=null;}

 Sample project(long time,State state,boolean cut){
   if(this.time==time&&this.state==state&&sceneCut==cut) return this;
   Sample copy=copy();
   copy.time=time; copy.state=state;
   copy.sceneCut=cut;
   return copy;
 }

 boolean sameSession(Sample other){
   return other.world==world&&other.revision==revision&&other.name.equals(name);
 }

 boolean displaced(Sample other,int limit){
   return plane!=other.plane||!state.actor.near(other.state.actor,limit);
 }

 boolean sameMap(Sample other){
   ActorData a=state.actor,b=other.state.actor;
   return !displaced(other,24)&&Instance.sameWindow(a.x,a.y,chunks,instance,b.x,b.y,other.chunks,other.instance);
 }

 ReplayClip.Location location(int offset){
   return new ReplayClip.Location(offset,plane,state.actor.x,state.actor.y,chunks,instance);
 }

 Timeline.Buffer pov;
 int world,plane,revision;
 int[] chunks;
 Instance instance;
 String name;
 CacheRequest.Look look;
 Crowd.Observation[] crowd;
 Crowd.Shot crowdShot;
 List<Loot.Stack>loot=List.of();
 Arena.Snapshot arena=Arena.Snapshot.EMPTY;
 boolean rich;
 State state=new State();
 OverheadData overheads;
 Stats stats;
 Items items;
 int pkVictimTotalLevel;
 ReplayClip.Score score;
 boolean ownHit;
 String fallenOpponent;
 LocalBankValue.Report bank;
 boolean hcw,death,deathDuringLoad;
 int kind=ReplayDetails.HCW;
 Levels.State levels;
}

@lombok.EqualsAndHashCode
static final class OverheadData{
 private static final int[][] EMPTY=new int[0][];
 int[][] player=EMPTY,npc=EMPTY;
 boolean player_bar;

 static OverheadData capture(Player player,NPC opponent){
   var data=new OverheadData();
   HeadIcon prayer=player.getOverheadIcon();
   int skull=player.getSkullIcon();
   boolean marked=skull>=0&&skull<=255;
   int count=(prayer==null?0:1)+(marked?1:0);
   data.player=count==0?EMPTY:new int[count][];
   if(prayer!=null) data.player[0]=new int[]{SpriteID.HEADICONS_PRAYER,prayer.ordinal()};
   if(marked) data.player[count-1]=new int[]{SpriteID.HEADICONS_PK,skull};
   data.player_bar=player.getHealthRatio()>=0;
   data.npc=opponent==null?EMPTY:icons(opponent.getOverheadArchiveIds(),opponent.getOverheadSpriteIds());
   return data;
 }

 private static int[][] icons(int[] ids,short[] frames){
   if(ids==null||frames==null) return EMPTY;
   int length=min(ids.length,frames.length);
   int[][] icons=length==0?EMPTY:new int[min(length,8)][];
   int count=0;
   for(int i=0;i<length&&count<icons.length;i++){
     if(ids[i]>=0&&ids[i]<=65535&&frames[i]>=0&&frames[i]<=255)
       icons[count++]=new int[]{ids[i],frames[i]};
   }
   return count==icons.length?icons:Arrays.copyOf(icons,count);
 }
}

private void observe(Player local,boolean death){
 if(subject(local)==null) return;
 var sample=new Sample();
 sample.death=death;
 observe(local,sample,null,null,false);
}

private void observe(Player p,Sample event,DeathBroadcast.Death pk,Player hitTarget,boolean ownHit){
 var worker=engine;
 if(p==null||worker==null) return;
 var epoch=worker.captureEpoch();
 if(epoch.mode!=captureModeReady) return;
 long t=now();
 boolean snapshot=pk!=null || event!=null && event.marker();
 if(!worker.captureDue(t,snapshot || event!=null && event.combat())) return;
 var composition=p.getPlayerComposition();
 if(composition==null) return;
 boolean hitsNpc=event!=null&&event.state.hit!=null&&ReplayClip.hitsNpc(event.state.hit);
 Actor interacting=p.getInteracting();
 if(!hitsNpc &&(event==null || event.state.shot==null) && interacting instanceof NPC) opponent=(NPC) interacting;
 var position=p.getWorldLocation();
 var opponentTile=opponent==null?null:opponent.getWorldLocation();
 if(opponent!=null&&position.distanceTo(opponentTile)>24) opponent=null;
 if(hitsNpc&&opponent==null) return;
 var view=p.getWorldView();
 if(opponent==null&&view!=null&&t>=nextOpponentSearch){
   nextOpponentSearch=t+200;
   for(NPC n:view.npcs())
     if(n.getInteracting()==p){
       opponent=n;
       opponentTile=n.getWorldLocation();
       break;
     }
 }
 var actor=ActorData.from(p,position,view);
 var overheads=OverheadData.capture(p,opponent);
 var last=previous;
 if(last!=null&&overheads.equals(last.overheads)) overheads=last.overheads;
 var priorNpc=last==null?null:last.state.npc;
 int priorModel=priorNpc==null?-1:priorNpc.id;
 int opponentModel=opponent==null?-1:resolvedNpcModel(opponent);
 var pose=opponentModel<0?null:ActorData.from(opponent,opponentTile,opponent.getWorldView());
 if(event==null&&lastLook!=null&&overheads==last.overheads&&opponentModel==priorModel
     && !actor.changedFrom(last.state.actor) &&(pose==null || !pose.changedFrom(priorNpc.actor))) return;
 Sample s=event==null?new Sample():event;
 boolean death=s.death;
 s.overheads=overheads;
 State d=s.state;
 d.actor=actor;
 var n=d.npc=pose==null?null:new NpcData();
 if(n!=null){
   n.id=opponentModel; n.actor=pose;
   n.hp=opponent.getHealthRatio();
   n.scale=opponent.getHealthScale();
   if(pose.motion!=null) n.index=opponent.getIndex();
 }
 s.name=p.getName();
 if(s.name==null) return;
 s.world=world(); s.revision=revision();
 s.plane=position.getPlane(); s.hcw=hardcore();
 var group=worker.group;
 if(death&&group!=null){
   s.groups=new HashMap<>();
   for(var room:group.rooms) if(room.joined()) s.groups.put(room.membership,room.mask);
   s.minigame=!s.hcw&&pkClips.minigame();
 }
 s.deathDuringLoad=loadDeath&&s.hcw&&loss.matches(s.name,s.world)&&loss.needsMarker(t);
 if(replayMode==SHARE&&pov.matches(p,s.world)) s.pov=pov.recording();
 s.rich=true;
 int ironKind=iron.source(s.name,s.world,t);
 if(!s.hcw&&ironKind!=0) s.kind=ironKind;
 d.hp=max(0,hp());
 if(skills==null||skillUpdate||snapshot){
   skills=SkillTab.capture(client,skills,death&&!s.hcw);
   skillUpdate=false;
 }
 s.levels=skills;
 if(snapshot){
   s.stats=Stats.capture(client); s.items=captureItems(client);
 }
 if(pk!=null) s.pkVictimTotalLevel=pk.totalLevel;
 if(death&&replayMode!=VIEWER_ONLY) s.bank=bankValue.reportFor(s.name,s.hcw);
 var appearance=CrowdCapture.reuseLook(composition,lastLook);
 if(appearance==lastLook&&!snapshot) s.look=last.look;
 else s.look=appearance.equipped(s.items==null?worn(client):s.items.equipment);
 s.instance=Instance.capture(view,s.plane,actor.x,actor.y,snapshot||last==null?null:last.instance);
 s.chunks=s.instance==null?null:s.instance.legacy;
 d.max_hp=client.getRealSkillLevel(Skill.HITPOINTS);
 d.camera=ReplayClip.standardCamera();
 if(opponent!=null && opponentModel!=priorModel || hitTarget!=null && !ownHit)
   crowd.sampleChanged();
 s.crowd=crowd.sample(p,opponent,n,t,cycle(),ownHit?hitTarget:null);
 if(hitTarget!=null){
   d.hitTarget=crowd.playerTarget(hitTarget,s.crowd);
   if(d.hitTarget<0) return;
 }
 if(n!=null) n.actorKey=crowd.key(opponent);
 s.arena=arena.current();
 s.loot=loot.sample(view,s.plane,d.actor.x,d.actor.y); s.time=t;
 if(death&&!s.hcw) pkClips.dying(client,s);
 DeathLife life=s.hcw?loss:ironKind!=0?iron:null;
 Consumer<Boolean>acknowledgement=death&&life!=null?captureAck(worker,ok->life.markerResult(t,ok)):null;
 if(engine==worker&&epoch.current()
    &&epoch.observe(s,pk!=null?pk.player:!s.hcw&&s.score!=null?s.fallenOpponent:null,acknowledgement)){
   acceptedHcwSample(t,s);
   if(death){
     if(!s.hcw) iron.captured(s.name,s.world,t,life==iron);
     if(life!=null) life.markerQueued(t);
   }
   previous=s; lastLook=appearance;
 }
}

private Consumer<Boolean>captureAck(Engine worker,Consumer<Boolean>result){
 var epoch=worker.captureEpoch();
 return ok->captureAcks.add(()->{
   if(engine==worker&&epoch.current()) result.accept(ok);
 });
}

private void drainAcks(){
 Runnable ack;
 while((ack=captureAcks.poll())!=null) ack.run();
 if(loss.marker>=0&&loss.ready(now())>=0&&client.getGameState()==LOADING&&loss.world==world()){
   String name=nameOf(local());
   if(blank(name)||loss.matches(name,loss.world)) confirmLoss(engine,loss);
 }
}

void acceptedHcwSample(long t,Sample s){
 if(s.death||!s.deathDuringLoad) loadDeath=false;
 if(!s.hcw||!s.name.equals(lastName)||s.world!=lastWorld||s.revision!=lastRevision)
   zeroAt=-1;
 lastName=s.hcw?s.name:null;
 if(!s.hcw) return;
 lastWorld=s.world; lastRevision=s.revision;
 lastSeen=t;
 if(s.state.hp==0) zeroAt=t;
 if(s.death) loss.marked(t,zeroAt>=0&&t>=zeroAt
    &&t-zeroAt<=Recorder.LOAD_GRACE_MS);
 loss.health(s.name,s.world,s.state.hp);
}

static Items captureItems(Client client){
 var inventory=slots(client.getItemContainer(InventoryID.INV),null);
 var equipment=worn(client);
 return inventory==null&&equipment==null?null:new Items(inventory,equipment);
}

private static int[] worn(Client client){ return slots(client.getItemContainer(InventoryID.WORN),Items.WORN);}

private static int[] slots(ItemContainer container,int[] order){
 if(container==null) return null;
 int count=order==null?Items.CAPACITY:order.length;
 int[] items=new int[count*2];
 for(int i=0;i<count;i++){
   int slot=order==null?i:order[i];
   if(slot>=container.size()) continue;
   var item=container.getItem(slot);
   if(item!=null&&item.getId()>=0&&item.getId()<=Items.MAX_ID&&item.getQuantity()>0){
     items[i*2]=item.getId();
     items[i*2+1]=item.getQuantity();
   }
 }
 return items;
}

@Subscribe public void onStatChanged(StatChanged event){ skillUpdate=true;}

private void updateIron(Player p,boolean deathCallback){
 if(p==null||!loggedIn()) return;
 if(hardcore()){ iron.reset(); return;}
 long t=now();
 String name=p.getName();
 int world=world(),hp=hp();
 iron.update(name,world,client.getAccountType(),
     client.getVarbitValue(net.runelite.api.gameval.VarbitID.GIM_HARDCORE_DEATHS),t);
 if(!deathCallback&&!p.isDead()&&hp>0) iron.alive();
 if(!deathCallback&&iron.marked()&&hp==0&&iron.canCapture(name,world,true)) observe(p,true);
 confirmLoss(engine,iron);
}

private void confirmLoss(Engine worker,DeathLife life){
 long time=now(),marker=life.ready(time);
 if(worker!=null&&marker>=0&&worker.confirm(time,marker,
     captureAck(worker,ok->life.confirmResult(marker,ok)))) life.confirmQueued(marker);
}

@Subscribe public void onGameTick(GameTick e){
 drainAcks();
 replayChat.expire(now());
 skillUpdate=true;
 Player player=local();
 updateIron(player,false);
 if(player!=null&&loggedIn()&&!hardcore()) pkClips.tick(client,items,now());
 var worker=engine;
 if(worker!=null){
   if(audience!=Audience.ALL&&now()>=refreshAt) refreshAudience(worker);
   if(ONLINE&&loggedIn()) worker.bindGroup(http,LIVE_RELAY,favorites,nameOf(player),settings.getRSProfileKey());
   worker.localPlayerName(nameOf(player));
   if(loss.active(now())&&player!=null&&loss.matches(player.getName(),world()))
     advanceLoss(worker,player);
 }
 crowd.projectiles.retire(cycle());
 observe(player,false);
}

static int motionInterval(Player player,NPC opponent){
 if(player.getInteracting()!=null||player.getHealthRatio()>=0
     || opponent!=null && opponent.getInteracting()==player) return 0;
 return 40;
}

private boolean captureSound(){ return replayMode==SHARE&&pov.ready()&&!gameEffects.emitting();}

@Subscribe(priority=-10000)
public void onSoundEffectPlayed(SoundEffectPlayed e){ if(captureSound()) pov.effects.sound(e,now());}

@Subscribe(priority=-10000)
public void onAreaSoundEffectPlayed(AreaSoundEffectPlayed e){
 if(captureSound()) pov.effects.area(e,now());
}

@Subscribe public void onClientTick(ClientTick e){
 drainAcks();
 long t=now();
 var worker=engine;
 if(worker==null) return;
 worker.smoothing=client.getAnimationInterpolationFilter();
 if(t>=warnAt&&loggedIn()){
   String warning=worker.takeCaptureWarning();
   if(warning!=null){
     warnAt=t+5000;
     client.addChatMessage(ChatMessageType.GAMEMESSAGE,"",warning,null);
   }
 }
 var projectiles=crowd.projectiles;
 projectiles.beginTick();
 var viewer=window;
 boolean detailed=!worker.lowOnMemory();
 Player player=detailed||projectiles.pending()!=0?subject():null;
 if(replayMode==SHARE&&detailed&&player!=null){
   pov.tick(client,t,viewer!=null&&viewer.pointerOverReplay());
 } else if(pov.ready()) pov.suspend(t);
 var track=viewer==null?null:viewer.effects();
 if(track!=null&&loggedIn()) gameEffects.tick(client,track,viewer.replayVolume(),t);
 if(projectiles.pending()!=0) projectiles.retry(player,cycle());
 if(detailed&&t>=nextMotion&&player!=null){
   int interval=motionInterval(player,opponent);
   nextMotion=t+interval;
   boolean arenaChanged=false;
   if(t>=nextArena){
     arenaChanged=arena.sample(client,player,opponent);
     nextArena=t+(interval==0&&arena.current().impacts.size()<=Arena.LEGACY_IMPACTS?40:100);
     var target=player.getInteracting();
     boolean zulrah=CrowdCapture.zulrah(opponent)||CrowdCapture.zulrah(target);
     projectiles.fallback(client,player,zulrah);
   }
   boolean changed=arenaChanged||loot.dirty()||crowd.needsSample(t);
   observe(player,changed?new Sample():null,null,null,false);
 }
 if(t-lastPulse<80) return;
 lastPulse=t;
 worker.pulse(t);
}

@Subscribe public void onItemSpawned(ItemSpawned event){ loot.changed(event.getTile());}

@Subscribe public void onItemDespawned(ItemDespawned event){ loot.changed(event.getTile());}

@Subscribe public void onItemQuantityChanged(ItemQuantityChanged event){ loot.changed(event.getTile());}

private void changedObject(TileObject object){ if(subject()!=null) arena.changed(object);}

@Subscribe public void onGameObjectSpawned(GameObjectSpawned e){ changedObject(e.getGameObject());}

@Subscribe public void onGameObjectDespawned(GameObjectDespawned e){ changedObject(e.getGameObject());}

@Subscribe public void onGroundObjectSpawned(GroundObjectSpawned e){ changedObject(e.getGroundObject());}

@Subscribe public void onGroundObjectDespawned(GroundObjectDespawned e){ changedObject(e.getGroundObject());}

@Subscribe public void onWallObjectSpawned(WallObjectSpawned e){ changedObject(e.getWallObject());}

@Subscribe public void onWallObjectDespawned(WallObjectDespawned e){ changedObject(e.getWallObject());}

@Subscribe public void onDecorativeObjectSpawned(DecorativeObjectSpawned e){
 changedObject(e.getDecorativeObject());
}

@Subscribe public void onDecorativeObjectDespawned(DecorativeObjectDespawned e){
 changedObject(e.getDecorativeObject());
}

@Subscribe public void onAnimationChanged(AnimationChanged e){
 Player local=subject();
 if(local==null) return;
 Actor actor=e.getActor();
 if(actor instanceof NPC&&actor!=opponent&&crowd.key(actor)>=0){
   crowd.sampleChanged();
   return;
 }
 if(actor==local){
   if(local.getInteracting() instanceof Player) crowd.sampleChanged();
 } else if(actor instanceof Player &&(actor.getInteracting()==local || local.getInteracting()==actor))
   crowd.sampleChanged();
 else if(actor!=opponent) return;
 observe(local,new Sample(),null,null,false);
}

@Subscribe public void onInteractingChanged(InteractingChanged e){
 Player local=local();
 if(local!=null &&((e.getSource()==local&&e.getTarget() instanceof Player)
     ||(e.getTarget()==local && e.getSource() instanceof Player))){
   crowd.rosterChanged(); crowd.sampleChanged();
   observe(local,false);
 }
}

@Subscribe public void onHitsplatApplied(HitsplatApplied e){
 Player p=subject();
 if(p==null) return;
 Actor a=e.getActor();
 Hitsplat splat=e.getHitsplat();
 Player target=null;
 if(a instanceof NPC &&(a==opponent || a==p.getInteracting()
     || splat.isMine() && crowd.key(a)>=0 && a.getWorldView()==p.getWorldView())){
   opponent=(NPC) a;
 } else if(a!=p){
   if(!(a instanceof Player)) return;
   target=(Player) a;
   if(!crowd.relevantHit(p,target,splat.isMine())) return;
 }
 int amount=splat.getAmount(),type=splat.getHitsplatType();
 boolean custom=type>=0&&type<=32765&&type!=(amount==0?12:16);
 int code=a instanceof NPC ?(custom?-type-1:1):custom?type+2:0;
 var sample=new Sample();
 sample.ownHit=target!=null&&splat.isMine();
 sample.state.hit=new int[]{code,amount};
 observe(p,sample,null,target,splat.isMine());
}

@Subscribe public void onProjectileMoved(ProjectileMoved e){
 Player player=subject();
 if(player!=null) crowd.projectiles.moved(e.getProjectile(),player,cycle());
}

private void recordProjectile(ShotData shot,Crowd.Shot crowded,NPC target){
 if(target!=null) opponent=target;
 var sample=new Sample();
 sample.state.shot=shot; sample.crowdShot=crowded;
 observe(subject(),sample,null,null,false);
}

@Subscribe public void onNpcSpawned(NpcSpawned e){ crowd.rosterChanged();}

@Subscribe public void onPlayerSpawned(PlayerSpawned e){ crowd.rosterChanged();}

@Subscribe public void onPlayerDespawned(PlayerDespawned e){ crowd.rosterChanged();}

@Subscribe public void onNpcDespawned(NpcDespawned e){
 crowd.rosterChanged();
 if(e.getNpc()==opponent) opponent=null;
}

private void observeLoss(Player player,Signal signal,String announcedPlayer,boolean canStartNextLife){
 var worker=engine;
 if(worker==null) return;
 long time=now();
 int world=world();
 String name=nameOf(player);
 boolean loading=client.getGameState()==LOADING;
 if(loading&&blank(name)&&lastName!=null
    &&lastWorld==world&&lastRevision==revision()
    &&time-lastSeen<=Recorder.LOAD_GRACE_MS) name=lastName;
 if(blank(name)){
   if(!loss.duringLoad(world,signal,announcedPlayer,time)) return;
 } else {
   if(signal==Signal.ANNOUNCEMENT
      &&!playerKey(name).equals(playerKey(announcedPlayer))) return;
   if(!hardcore()&&!(loss.matches(name,world)&&loss.pending(world,time))) return;
   loss.signal(name,world,signal,time,canStartNextLife);
 }
 if(loading&&loss.needsMarker(time)) loadDeath=true;
 advanceLoss(worker,player);
}

private void advanceLoss(Engine worker,Player player){
 if(loss.needsMarker(now())) observe(player,true);
 confirmLoss(worker,loss);
}

@Subscribe public void onPlayerLootReceived(PlayerLootReceived event){ pkClips.loot(event,items);}

@Subscribe public void onActorDeath(ActorDeath e){
 drainAcks();
 var actor=e.getActor();
 if(!(actor instanceof Player)) return;
 var local=local();
 if(actor==local){
   updateIron(local,true);
   captureLocalLoss(local,false);
   return;
 }
 var target=(Player) actor;
 if(local==null||target.getName()==null||!crowd.recentlyFought(target,now())) return;
 var sample=new Sample();
 if(hardcore()){
   if(replayMode==LOCAL) return;
   sample.fallenOpponent=playerKey(target.getName());
 } else {
   sample.score=pkClips.fallen(client,config,target,now());
   if(sample.score==null) return;
   sample.fallenOpponent=ReplayNames.player(target.getName());
 }
 crowd.sampleChanged();
 observe(subject(local),sample,null,null,false);
}

private void captureLocalLoss(Player local,boolean chat){
 if(!hardcore()){
   if(local!=null && iron.canCapture(local.getName(),world(),hp()==0 || !chat && local.isDead())) observe(local,true);
   if(!chat) return;
 }
 observeLoss(local,Signal.DEATH,null,hp()==0);
}

@Subscribe public void onMenuOptionClicked(MenuOptionClicked e){
 if(replayMode==SHARE&&pov.ready()) pov.action(client,e,now());
}

@Subscribe public void onWidgetLoaded(WidgetLoaded e){
 drainAcks();
 if(Capture.privateGroup(e.getGroupId())) pov.suspend(now());
 if(e.getGroupId()==InterfaceID.HC_DEATH_CHOICE)
   observeLoss(local(),Signal.CHOICE,null,true);
}

@Subscribe public void onChatMessage(ChatMessage event){
 drainAcks();
 var worker=engine;
 if(worker==null) return;
 GameState state=client.getGameState();
 if(state!=LOGGED_IN&&state!=LOADING) return;
 String line=DeathBroadcast.announcement(event);
 if(line==null) return;
 if(event.getType()==ChatMessageType.GAMEMESSAGE){
   if(!hardcore()){
     iron.message(line,now());
     pkClips.message(line,now());
   }
   if("Oh dear, you are dead!".equals(line)){
     captureLocalLoss(local(),true);
     return;
   }
 }
 var death=DeathBroadcast.parse(line);
 if(death==null) return;
 Player player=local();
 String name=nameOf(player);
 var mode=replayMode;
 boolean named=!blank(name),own=!named||playerKey(name).equals(playerKey(death.player));
 if(state==LOGGED_IN&&mode==SHARE&&hardcore()&&named
     &&(!own || loss.ack==DeathLife.Ack.CONFIRMED && loss.matches(name,world())))
   worker.forwardAnnouncement(event);
 worker.onBroadcast(death,event.getTimestamp(),mode==SHARE?name:null);
 if(own) observeLoss(player,Signal.ANNOUNCEMENT,death.player,true);
 else if(mode!=LOCAL&&death.killedBy(name)&&hardcore())
   observe(subject(player),new Sample(),death,null,false);
}

@Subscribe public void onGameStateChanged(GameStateChanged e){
 var state=e.getGameState();
 boolean online=state==LOGGED_IN,loading=state==LOADING;
 boolean logout=state==LOGIN_SCREEN,disconnect=state==HOPPING||state==CONNECTION_LOST;
 if(logout||disconnect) resetLife();
 else if(!online) pov.suspend(now());
 var worker=engine;
 if(online&&worker!=null) worker.regularWorld(!hardcore());
 if(logout) replayChat.clear();
 else if(disconnect) replayChat.stopAnnouncements();
 if(worker!=null) worker.setClientRevision(online?revision():0);
 if(online||logout){
   if(worker!=null) refreshAudience(worker);
   filtersChanged();
 }
 if(logout){
   hiscores.cancel();
   bankValue.stop();
   if(worker!=null) worker.clear();
 }
 if(logout||disconnect||loading){
   if(loading) clearCapture(true);
   if(worker!=null){
     if(disconnect) worker.clearAnnouncements();
     worker.leave(now(),loading);
   }
 } else if(!online) resetScene();
}
}
