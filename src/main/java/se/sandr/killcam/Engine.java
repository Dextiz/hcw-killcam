package se.sandr.killcam;

import static se.sandr.killcam.Upload.*;
import static java.lang.Math.*;
import static java.util.concurrent.TimeUnit.*;
import static se.sandr.killcam.CaptureQueue.Kind.*;
import static se.sandr.killcam.KillCamRuntime.*;
import static se.sandr.killcam.RecentDeaths.*;
import static se.sandr.killcam.RecentDeaths.Delivery.*;
import static se.sandr.killcam.ReplayDetails.HCW;
import static se.sandr.killcam.Pair.*;
import static se.sandr.killcam.Playback.*;
import static se.sandr.killcam.Rasterizer.*;
import java.io.*;
import java.lang.ref.SoftReference;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import lombok.*;
import net.runelite.api.events.ChatMessage;
import okhttp3.*;
import lombok.extern.slf4j.Slf4j;
import se.sandr.killcam.CaptureQueue.Kind;
import se.sandr.killcam.Library.Entry;
import se.sandr.killcam.KillCamConfig.*;

@Slf4j
final class Engine implements AutoCloseable{
private static final int MAX_PENDING=64,PK_LIMIT=8;
private static final long QUEUE_TTL=HOURS.toMillis(3);
static final long MODEL_BUDGET=32L<<20,MEMORY_RETRY_MS=5000;
static final String LOW_MEMORY_NOTICE="RuneLite is low on memory. Try playing this replay again shortly.";
static ThreadFactory daemon(String name){
 return action->{
   var thread=new Thread(action,name);
   thread.setDaemon(true);
   return thread;
 };
}

private final ScheduledThreadPoolExecutor worker=new ScheduledThreadPoolExecutor(1,daemon("hcw-kill-cam")){
 @Override protected void terminated(){ releaseScene();}
};
private final Semaphore tasks=new Semaphore(256),finalizations=new Semaphore(32);
private final CaptureQueue capture=new CaptureQueue();
private final Object gate=new Object();
private final ThreadPoolExecutor ranker=new ThreadPoolExecutor(1,1,0,MILLISECONDS,
   new ArrayBlockingQueue<>(16),daemon("hcw-kill-cam-ranking"));
private volatile Epoch epoch=new Epoch(0,0,null,null,false);
private Epoch recording;
private final Recorder recorder=new Recorder();
final LocalBuffer history=new LocalBuffer();
volatile int bufferSeconds;
volatile Group group;
private volatile ReplayArchiveClient manualCodes;
private int part,nextPart;
private long waitStart,seekAt,spare,sweepAt;
private final List<Recorder>opponents=new ArrayList<>();
private volatile RasterBuffers raster;
final RecentDeaths recent=new RecentDeaths();
private final List<Screening>pending=new ArrayList<>(MAX_PENDING+2);
private volatile Announcements<Death>announcements=new Announcements<>();
private final Listener listener;
private volatile long resumeAt=Long.MIN_VALUE;
private long sampledAt=Long.MIN_VALUE;
private volatile String ownerKey;
private volatile Epoch.Transmission transfer;
private volatile Display display=Display.SOUND;
private volatile Epoch active=epoch;
private volatile int clientRevision=-1,sceneId;
private Screening screen;
private volatile long query,autoVersion,accountVersion;
private volatile ReplayScene scene,upcoming;
private volatile Pair pair;
private Death primary;
private final AtomicReference<ArchiveLookup>searchJob=new AtomicReference<>();
private Playback playback;
private boolean dirty;
volatile IntPredicate smoothing;
private IntPredicate displayedFilter;

@RequiredArgsConstructor
private final class Screening{
 final ReplayClip direct;
 final Death entry;
 final long expiresAt;
 final boolean manual;
 int attempts;
 long started;
 boolean shown,search;

 boolean priority(){ return manual||attempts>0;}
 boolean enabled(){ return manual||autoplay;}
 boolean excluded(){ return !manual&&entry!=null&&!allowed(entry);}
 boolean removed(){ return entry!=null&&inbox.removed(entry.id);}

 void open(long now) throws IOException{
   started=now; search=manual;
   var clip=direct!=null?direct:entry.playback();
   part=0;
   waitStart=seekAt=0;
   scene=new ReplayScene(clip);
   raster=new RasterBuffers(clip.pov,listener.viewWidth()>=0);
   sceneId++;
   primary=!clip.localOnly()&&clip.kind==HCW?entry:null;
   spare=0;
   load(scene,MODEL_BUDGET);
 }

 void firstFrame(){
   played(scene.clip.playedId,scene.clip);
   shown=true;
   if(!manual&&autoplay&&!scene.clip.test) listener.death();
   findPerspective();
 }

 void retry(){ if(!shown&&enabled()&&++attempts<=2) pending.add(0,this);}
}

final Inbox inbox=new Inbox();
private volatile int sources=HCW;
private volatile boolean regularWorld,notices,autoplay,closed,editing;
private boolean worldKnown;

synchronized void regularWorld(boolean regular){
 if(worldKnown&&regularWorld==regular) return;
 worldKnown=true; regularWorld=regular;
 announcements=new Announcements<>();
 syncNotices();
}

private boolean contributing(){
 return worldKnown&&!regularWorld&&clientRevision>0&&automaticSharing();
}

private void syncNotices(){
 var relay=epoch.relay;
 if(relay!=null){
   relay.notices(regularWorld&&notices); relay.contributing(contributing());
 }
}

synchronized void forwardAnnouncement(ChatMessage event){
 if(contributing()) epoch.relay.forwardAnnouncement(event);
}

synchronized void notices(boolean enabled){
 if(notices==enabled) return;
 notices=enabled;
 if(regularWorld) announcements=new Announcements<>();
 if(epoch.relay!=null) epoch.relay.notices(regularWorld&&enabled);
}

void filters(int kinds,int minimum){
 sources=kinds;
 inbox.configure(kinds,minimum);
 var r=epoch.relay;
 if(r!=null) r.sources(kinds);
 prunePending();
}

boolean audience(Set<String>players){
 if(!inbox.audience(players)) return false;
 prunePending();
 return true;
}

void display(Display mode){
 display=mode;
 inbox.icons(mode==Display.CAMERA);
 setAutomaticEnabled(mode==Display.POPUP);
}

private void prunePending(){
 var lookup=searchJob.get();
 if(lookup!=null&&!lookup.eligible()) lookup.finish();
 submit(()->{
   pending.removeIf(Screening::excluded);
   if(screen!=null&&!screen.shown&&screen.excluded()) end();
   if(pair!=null&&!eligiblePair()) unpair();
   if(playback!=null&&primary!=null&&pair==null){
     var loading=searchJob.get();
     if(loading!=null&&loading.active()) return;
     query++;
     screen.search=screen.manual;
     findPerspective();
   }
 },null);
}

private boolean visible(Death entry){ return !entry.remote||allowed(entry);}
private boolean allowed(Death entry){ return !inbox.removed(entry.id)&&inbox.allowed(entry,entry.filterTotal);}

@RequiredArgsConstructor
final class ArchiveLookup{
 final Death base;
 private final long ticket=++query;
 private final Epoch origin=epoch;
 private ReplayArchiveClient.Entry other;

 boolean current(){
   return origin.current()&&scene!=null&&pair==null&&query==ticket
      &&!lowOnMemory()&&available(base,now());
 }

 private boolean eligible(){
   return allowed(base) &&(other==null || inbox.allowed(other,other.total));
 }

 private boolean active(){ return searchJob.get()==this&&eligible()&&current();}

 private void finish(){ searchJob.compareAndSet(this,null);}

 void searchArchive(){
   var source=archive();
   if(source==null||base.archiveSelection==null||!current()) return;
   source.nearby(base.archiveSelection).thenAccept(entries->{
     for(var e:entries){
       if(!possible(base,e)) continue;
       if(other!=null) return;
       other=e;
     }
     if(other==null||!current()) return;
     if(eligible()&&current()) searchJob.set(this);
     if(!active()) return;
     source.download(other,Engine.this::lowOnMemory).whenComplete((d,error)->{
       if(error==null&&active()) found(d);
       finish();
     });
   });
 }

 void found(Death candidate){
   if(matches(base,candidate)) submit(()->{
     if(current()&&base==shared(primary)){
       query++;
       loadAlternate(base,candidate);
     }
   });
 }
}

private void cacheIncoming(Death entry){
 if(!entry.remote||entry.cacheQueued||!allowed(entry)) return;
 entry.cacheQueued=true;
 listener.received(entry);
}

private void remember(Death entry){ if(recent.remember(entry)) listener.historyChanged();}

private boolean notifyReady(Death entry){
 cacheIncoming(entry);
 matchActive(entry);
 if(!inbox.offer(entry)){
   var base=shared(entry);
   if(base!=null&&allowed(base)) for(var other:visibleDeaths()) if(matches(base,shared(other))){
     listener.dual(entry.id,other.id);
     break;
   }
   return false;
 }
 var mode=display;
 if(!autoplay &&(mode==Display.CAMERA || mode==Display.SOUND)) listener.death();
 listener.newDeath(entry);
 return true;
}

interface Listener{
 default void moderated(String ids){}
 void historyChanged();
 void received(Death entry);
 void newDeath(Death entry);
 void dual(UUID first,UUID second);
 ReplayStyle replayStyle();
 boolean loopReplays();
 void announcement(HcwNotice notice);
 void loadAssets(Assets assets);
 void open(int id,ReplayClip replay);
 void perspective(int id,ReplayClip clip);
 void findPerspective(ArchiveLookup lookup);
 void withRevision(IntConsumer action);
 void frame(Rasterizer source);
 int viewWidth();
 void end();
 void death();
 void notice(String message);
 void deliveryChanged();
 void ownDeathSaved();
 CompletableFuture<Stats>atDeath(String name);
 CompletableFuture<Boolean>acceptsDeath(String player,int total);
}

Engine(Listener listener){
 this.listener=listener;
 worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
 worker.execute(this::pump);
}

synchronized void setRelayMode(OkHttpClient http,HttpUrl endpoint,boolean send,Library store){
 if(closed) return;
 synchronized(gate){
   var old=epoch;
   if(old.relay!=null) old.relay.close();
   ReplayRelay client=null;
   try{
     if(endpoint!=null){
       client=new ReplayRelay(http,endpoint);
       client.sources(sources);
     }
   } finally{
     new Epoch(old.mode+1,old.session,store,client,send).start(false);
   }
 }
}

synchronized void setAutomaticEnabled(boolean enabled){
 if(closed||autoplay==enabled) return;
 autoVersion++;
 autoplay=enabled;
 if(!enabled) worker.execute(()->{
   pending.removeIf(p->!p.manual);
   if(screen!=null&&!screen.manual&&playback==null) end();
 });
}

String uploadMode(){
 var run=epoch;
 if(closed||run.relay==null) return "Local only";
 return run.sending?"Sharing on":"Viewer only";
}

ReplayArchiveClient archive(){
 var relay=epoch.relay;
 return relay==null||closed?null:relay.archive;
}

ReplayArchiveClient codes(){
 var online=archive();
 return online!=null?online:manualCodes;
}

long session(){ return epoch.session;}
long account(){ return accountVersion;}

synchronized void bindGroup(OkHttpClient http,HttpUrl endpoint,Library store,String name,String profile){
 if(name==null||profile==null||closed) return;
 String player=playerKey(name);
 if(group!=null&&player.equals(group.player)&&profile.equals(group.profile)) return;
 leaveGroupSession();
 manualCodes=new ReplayArchiveClient(http,endpoint);
 group=new Group(Network.timed(http,12),endpoint.resolve("groups"),store,player,profile,listener);
 group.start();
 listener.historyChanged();
}

private void leaveGroupSession(){
 if(manualCodes!=null) manualCodes.close();
 manualCodes=null;
 if(group!=null) group.close();
 group=null;
}
Epoch captureEpoch(){ return epoch;}

private boolean sameSession(){ return active.session==epoch.session;}

synchronized void setClientRevision(int revision){
 clientRevision=revision;
 if(revision==0) localPlayerName(null);
 syncNotices();
}

synchronized void localPlayerName(String name){
 String key=epoch.store==null||name==null?null:playerKey(name);
 if(Objects.equals(key,ownerKey)) return;
 var share=transfer;
 if(share!=null&&share.cancel()) transfer=null;
 accountVersion++;
 ownerKey=key;
 listener.historyChanged();
}

boolean automaticSharing(){ return epoch.sharing();}

boolean hasRecentDeaths(){ return !closed&&sameSession()&&recent.available();}

List<Death>visibleDeaths(){
 if(!sameSession()) return List.of();
 var entries=recent.visibleDeaths(now());
 entries.removeIf(entry->!visible(entry));
 return entries;
}

Death findDeath(String player,long announcedAt,int revision){
 var entry=sameSession()?recent.find(player,announcedAt,revision,now()):null;
 return entry!=null&&visible(entry)?entry:null;
}

void playRecentDeath(UUID id){
 submit(()->{
   var entry=recent.get(id,now());
   if(entry==null) inbox.dismiss(id);
   else if(visible(entry)) replay(entry,entry.revision);
 });
}

CompletableFuture<Boolean>acceptsDeath(ReplayArchiveClient.Entry entry){
 return listener.acceptsDeath(entry.displayName,entry.total);
}

void playHistoryDeath(Death entry){
 listener.withRevision(revision->submit(()->{
   if(entry.visible&&entry.expiresAt>now()&&visible(entry)) replay(entry,revision);
 }));
}

void playFavorite(Library store,Entry entry){ playFile(store,entry,entry.edited);}

void playFull(Library store,Entry entry){ playFile(store,entry,true);}

private void playFile(Library store,Entry entry,boolean full){
 listener.withRevision(revision->submit(()->open(true,()->{
   if(entry.remote) replay(entry.replay(store),revision);
   else if(full){
     var original=entry.edited?null:store.decode(entry,false,true,false).clip;
     var recording=new Extended(store,entry,true,original);
     prioritize(recording.read(0),revision,null,Long.MAX_VALUE);
   }
   else {
     var file=store.decode(entry,false,true,true);
     file.clip.playedId=entry.id;
     if(entry.extended) file.clip.extended=new Extended(store,entry,false,file.clip);
     prioritize(file.clip,revision,entry.live(recent,now(),file.base),Long.MAX_VALUE);
   }
 })));
}

void playLatestDeath(String player,int revision){
 submit(()->{
   var entry=recent.latest(player,revision,now(),this::visible);
   if(entry==null) listener.notice("No recent replay.");
   else replay(entry,entry.revision);
 });
}

private void replay(Death entry,int revision){
 if(inbox.removed(entry.id)) return;
 open(false,()->{
   recent.applyNotice(entry,now());
   var clip=entry.playback();
   clip.playedFingerprint=Arrays.hashCode(entry.data);
   prioritize(clip,revision,entry,entry.expiresAt);
 });
}

private interface Selection{ void load() throws IOException;}

private void open(boolean saved,Selection selection){
 if(!canPlay()) return;
 try{ selection.load();} catch(IOException e){
   log.debug("Replay open failed",e);
   if(saved) listener.notice("Cannot open saved replay.");
 }
}

private void prioritize(ReplayClip clip,int revision,Death entry,long deadline){
 if(!canPlay()) return;
 clip.revision=revision;
 if(clip.extended==null||!clip.extended.full) deadline=min(deadline,now()+RETENTION_MS);
 if(scene!=null) end();
 pending.removeIf(p->p.manual);
 pending.add(0,new Screening(clip,entry,deadline,true));
}

private boolean canPlay(){
 if(!lowOnMemory()) return true;
 listener.notice(LOW_MEMORY_NOTICE);
 return false;
}

private ReplayScene activeScene(){ return pair!=null&&pair.selected?pair.scene:scene;}

private boolean isAlternate(ReplayScene target){
 var current=pair;
 return current!=null&&current.scene==target;
}

private void matchActive(Death arrival){
 if(primary==null||playback==null||!primary.player.equals(arrival.player)) return;
 if(pair!=null){
   Death view=shared(arrival);
   if(!eligiblePair() || view!=null && !view.id.equals(pair.other.id)
      &&matches(shared(primary),view)) unpair();
 } else findPerspective();
}

private boolean eligiblePair(){ return eligiblePair(shared(primary),pair.other,now());}

private boolean available(Death entry,long time){ return entry.expiresAt>time&&allowed(entry);}

private boolean eligiblePair(Death base,Death other,long time){
 return matches(base,other)&&available(base,time)&&available(other,time);
}

private void findPerspective(){
 if(pair!=null||spare<=0||lowOnMemory()) return;
 Death base=shared(primary);
 recent.applyNotice(base,now());
 if(base==null||!available(base,now())||killer(base)==null) return;
 Death other=null;
 for(Death entry:visibleDeaths()){
   Death view=shared(entry);
   if(!matches(base,view)||!allowed(view)) continue;
   if(other==null) query++;
   else if(!other.id.equals(view.id)) return;
   other=view;
 }
 if(other!=null) loadAlternate(base,other);
 else if(screen.search){
   screen.search=false;
   listener.findPerspective(new ArchiveLookup(base));
 }
}

private void loadAlternate(Death base,Death other){
 long time=now();
 recent.applyNotice(base,time); recent.applyNotice(other,time);
 if(pair!=null||lowOnMemory()||!eligiblePair(base,other,time)) return;
 try{
   var clip=other.playback();
   if(!Codec.validRelayPayload(clip)||!sameScene(scene.clip,clip)) return;
   clip.playedFingerprint=Arrays.hashCode(other.data);
   clip.revision=scene.clip.revision;
   clip.stats=Stats.forClip(clip);
   pair=new Pair(other,clip,scene);
   load(pair.scene,spare);
 } catch(IOException|RuntimeException|OutOfMemoryError error){
   cameraFailed(error);
 }
}

private void load(ReplayScene view,long budget){ listener.loadAssets(new Assets(view,budget));}

private void finishAlternate(ReplayScene target){
 if(pair.ready) return;
 if(lowOnMemory()||!target.hasPlayerModel()||!eligiblePair()){
   unpair();
   return;
 }
 raster.include(target.clip);
 pair.ready=true;
 if(pair.partner(false)!=null) dirty=true;
 listener.perspective(sceneId,target.clip);
}

private void selectPerspective(int view){
 if(pair==null||!pair.ready) return;
 if(!eligiblePair()){
   unpair();
   return;
 }
 boolean split=view==SPLIT_SCREEN;
 if(split &&(!scene.clip.hasRealView() || !pair.scene.clip.hasRealView())) return;
 boolean next=split?pair.selected :(view==PK_CAM)!=(scene.clip.pkVictim!=null);
 if(split==pair.split&&next==pair.selected) return;
 boolean in3d=playback.camera!=null||!activeScene().clip.hasRealView();
 pair.split=split; pair.selected=next;
 long now=now();
 var other=pair.visible()?pair.scene.clip:scene.clip;
 playback.switchRecording(scene.clip.startWith(other),scene.clip.endWith(other),now);
 var target=activeScene();
 if(!split&&in3d&&target.clip.hasRealView())
   playback.camera=target.camera(playback.time(now)+target.clip.playbackOffset);
 dirty=true;
}

private void leaveSplitFor3D(){
 if(pair!=null&&pair.split&&playback.camera!=null){
   pair.split=false;
   if(!pair.selected) playback.range(scene.clip.firstTime,scene.clip.endTime(),now());
 }
}

private void unpair(){
 var previous=pair;
 if(previous==null) return;
 pair=null;
 if(previous.visible()) playback.switchRecording(scene.clip,now());
 if(previous.ready){
   dirty=true;
   listener.perspective(sceneId,null);
 }
}

private void cameraFailed(Throwable error){
 if(error instanceof OutOfMemoryError) abandonCamera();
 else {
   unpair();
   log.debug("Second replay camera unavailable",error);
 }
}

private void abandonCamera(){
 spare=0;
 unpair();
}

boolean lowOnMemory(){ return now()<resumeAt;}
boolean canPreview(){ return !closed&&clientRevision!=0&&scene==null&&!lowOnMemory();}

void allocationFailed(){ resumeAt=now()+MEMORY_RETRY_MS;}

boolean captureDue(long now,boolean event){
 return event || capture.roomForMotion() &&(!lowOnMemory() || sampledAt==Long.MIN_VALUE
    ||now<sampledAt||now-sampledAt>=500);
}

String takeCaptureWarning(){ return capture.takeWarning();}

void pulse(long now){
 var run=epoch;
 run.queue(MOTION,()->run.finish(now));
}

boolean confirm(long now,long death,Consumer<Boolean>ack){ return epoch.confirm(now,death,ack);}

void leave(long now,boolean loading){
 var run=epoch;
 run.queue(BOUNDARY,()->{
   if(loading) recorder.loading(now);
   else recorder.leave(now);
   for(var pk:opponents) pk.leave(now);
   run.finish(now);
 });
}

private void resetOwner(){
 accountVersion++;
 transfer=null; ownerKey=null;
}

synchronized void clear(){
 if(closed) return;
 leaveGroupSession();
 synchronized(gate){
   var e=epoch;
   new Epoch(e.mode,e.session+1,e.store,e.relay,e.sending).start(true);
 }
}

synchronized void clearAnnouncements(){
 if(closed) return;
 worldKnown=false;
 syncNotices();
 if(epoch.relay!=null) epoch.relay.resetSubscription();
 announcements=new Announcements<>();
}

void onBroadcast(DeathBroadcast.Death death,int timestamp,String localPlayer){
 var run=epoch;
 if(death==null||run.relay==null||closed) return;
 long now=now();
 boolean ownDeath=localPlayer!=null&&playerKey(localPlayer).equals(playerKey(death.player));
 run.relay.announce(death,timestamp);
 if(ownDeath&&death.killer!=null) run.queue(DEATH,()->{
   recorder.nameKiller(now,death.player,death.killer);
   submit(()->{
     if(run.current()) confirmOwnOpponent(death,now);
   },null);
 });
}

private void confirmOwnOpponent(DeathBroadcast.Death death,long time){
 Death match=null;
 for(Death entry:recent.visibleDeaths(now())){
   if(entry.remote||entry.pk||entry.kind!=HCW
      ||entry.recordedAt<time-DeathConfirmation.ANNOUNCEMENT_MS||entry.recordedAt>time
      ||!entry.player.equals(playerKey(death.player))
       || entry.shared==null && entry.upload==null && entry.delivery!=FAILED) continue;
   if(match!=null) return;
   match=entry;
 }
 if(match==null || match.opponentChecked && match.announcedOpponent==null) return;
 String killer=match.announcedOpponent==null||death.killedBy(match.announcedOpponent)?death.killer:null;
 match.confirmOpponent(killer);
 if(match.shared!=null) match.shared.confirmOpponent(killer);
 matchActive(match);
}

void control(int id,char op,int a,int b){
 var buffers=raster;
 var queued=buffers!=null&&id==sceneId &&(op=='t'||op=='d'||op=='p')
    ?buffers.commands:null;
 if(queued!=null) queued.incrementAndGet();
 boolean accepted=submit(()->{
   if(queued!=null) queued.decrementAndGet();
   if(scene==null||id!=sceneId||playback==null) return;
   if(op=='x') end();
   else if(op=='F'||op=='E'){
     var ext=scene.clip.extended;
     if(ext==null || ext.edited && op=='F') return;
     if(op=='F') playFile(ext.store,ext.entry,!ext.full);
     else if(ext.full&&!editing){
       editing=true;
       var run=epoch;
       daemon("hcw-clip-editor").newThread(()->{
         try{
           ext.save(a,b);
           if(run.current()){
             listener.ownDeathSaved(); listener.notice("New replay saved in Local.");
           }
         } catch(IOException|RuntimeException failure){
           if(run.current()) listener.notice("Could not save edited replay.");
         } finally{ editing=false;}
       }).start();
     }
   }
   else if(op=='v' &&(a==PK_CAM || a==DEATH_CAM || a==SPLIT_SCREEN)) selectPerspective(a);
   else if(playback.control(op,a,b,activeScene(),waitStart==0?now():waitStart)){
     if(op=='t') seekAt=now()+70;
     leaveSplitFor3D();
     dirty=true;
   }
   if(op=='v'&&dirty&&!playback.playing&&nextPump!=null&&nextPump.cancel(false))
     nextPump=schedule(this::pump,0,NANOSECONDS);
 },op=='x'?null:tasks);
 if(!accepted&&queued!=null) queued.decrementAndGet();
}

private boolean submit(Runnable task){ return submit(task,tasks);}

private boolean submit(Runnable task,Semaphore slots){
 long ticket=session();
 if(closed || slots!=null && !slots.tryAcquire()) return false;
 if(schedule(()->{
   try{
     if(!closed&&ticket==session()&&ticket==active.session) task.run();
   } catch(RuntimeException|OutOfMemoryError error){
     if(slots==finalizations) capture.criticalLoss(DEATH);
     if(error instanceof OutOfMemoryError) outOfMemory();
     else log.warn("Replay event failed",error);
   } finally{
     if(slots!=null) slots.release();
   }
 },0,NANOSECONDS)!=null) return true;
 if(slots!=null) slots.release();
 return false;
}

@RequiredArgsConstructor
final class Epoch{
 final long mode,session;
 final Library store;
 final ReplayRelay relay;
 final boolean sending;

 boolean sharing(){ return sending&&relay!=null&&current();}

 boolean current(){ return !closed&&epoch==this;}

 boolean ready(){ return current()&&active==this;}

 void start(boolean logout){
   epoch=this;
   resetOwner();
   if(logout) worldKnown=false;
   syncNotices();
   if(logout){
     listener.historyChanged();
     if(relay!=null){
       relay.resetSubscription(); relay.cancelUploads();
     }
     sampledAt=Long.MIN_VALUE;
   }
   worker.execute(()->{
     pending.clear(); inbox.clear();
     announcements.clear();
     if(logout) recent.clear();
     else for(var entry:recent.visibleDeaths(now())){
       entry.upload=null; entry.shared=null;
       if(entry.delivery==SENDING){
         try{ delivery(entry,null,PRIVATE);}
         catch(RuntimeException error){ log.warn("Could not update replay status",error);}
       }
     }
     try{
       if(logout || screen!=null && !screen.manual) end();
       else if(primary!=null) unpair();
     } finally{
       primary=null; active=this;
     }
     if(logout) listener.historyChanged();
   });
   queue(BOUNDARY,()->{});
 }

 private boolean queue(Kind kind,Runnable action){
   return !closed&&capture.submit(kind,()->{
     if(!current()) return;
     if(recording!=this){
       if(recording!=null&&recording.store==store)
         complete(recorder.takePending("session or mode changed"),now());
       recorder.reset(); history.reset();
       opponents.clear(); recording=this;
     }
     try{
       action.run();
     } catch(RuntimeException|OutOfMemoryError error){
       capture.criticalLoss(kind);
       if(error instanceof OutOfMemoryError){
         recorder.reset(); opponents.clear();
         allocationFailed();
         submit(Engine.this::outOfMemory,null);
       } else log.warn("Capture event failed",error);
     }
   });
 }

 private CompletableFuture<Stats>rank(String player){
   return CompletableFuture.supplyAsync(()->{
     synchronized(gate){
       return sharing()?listener.atDeath(player):CompletableFuture.<Stats>completedFuture(null);
     }
   },ranker).thenCompose(request->request);
 }

 boolean observe(Sample sample,String pkVictim,Consumer<Boolean>ack){
   long now=sample.time;
   if(!current()) return false;
   boolean marker=pkVictim!=null||sample.marker(),combat=sample.combat();
   if(!captureDue(now,marker||combat)) return false;
   var kind=marker?DEATH:combat?COMBAT:MOTION;
   boolean accepted=queue(kind,()->{
     boolean marked=false;
     try{
       if(sample.death){
         if(recorder.recordingEvent()) complete(recorder.finish(now,true),now);
         complete(recorder.takePending("new death signal"),now);
       }
       marked=append(sample,pkVictim,combat);
     } finally{
       if(ack!=null) ack.accept(marked);
     }
     finish(now);
   });
   if(accepted) sampledAt=now;
   return accepted;
 }

 private boolean append(Sample frame,String victim,boolean combat){
   for(var pk:opponents) pk.sample(frame);
   if(victim!=null &&(frame.hcw?sending || relay!=null && store!=null:frame.score!=null && store!=null)
      &&opponents.size()<PK_LIMIT&&opponents.stream().noneMatch(pk->pk.recordingPkOf(victim))){
     var pk=recorder.forkForPk(frame,victim);
     if(pk!=null){
       opponents.add(pk);
       if(frame.hcw&&sharing()) pk.requestRanking(this::rank);
     }
   }
   var result=recorder.append(frame);
   if(result.marked||result==Recorder.Recorded.STORED)
     history.append(frame,bufferSeconds,store);
   if(combat&&result==Recorder.Recorded.CAPACITY) capture.criticalLoss(COMBAT);
   if(frame.death&&!result.marked) capture.criticalLoss(DEATH);
   return result.marked;
 }

 boolean confirm(long now,long death,Consumer<Boolean>ack){
   return queue(DEATH,()->{
     boolean confirmed=false;
     try{
       confirmed=recorder.confirm(now,death);
       if(!confirmed) capture.criticalLoss(DEATH);
     } finally{
       if(ack!=null) ack.accept(confirmed);
     }
     if(confirmed&&sharing()) recorder.requestRanking(this::rank);
     finish(now);
   });
 }

 private void finish(long now){
   if(!current()) return;
   complete(recorder.finish(now),now);
   opponents.removeIf(pk->{
     complete(pk.finish(now),now);
     return !pk.recordingEvent();
   });
 }

 private void complete(ReplayClip clip,long now){
   if(clip==null) return;
   boolean sameSession=recording.session==session;
   if(sameSession&&clip.partialView) capture.povGap();
   synchronized(gate){
     if(current()&&!submit(()->record(clip,now,sameSession),finalizations)){
       capture.criticalLoss(DEATH);
       log.warn("Replay queue full.");
     }
   }
 }

 private void record(ReplayClip clip,long when,boolean sameSession){
   if(!current()) return;
   if(clip.normalWorld&&clip.pkVictim!=null&&!clip.score.credited) return;
   boolean persist=store!=null &&(clip.localOnly() || clip.isOwnDeath() || !sending && relay!=null && clip.isOwnRecording());
   Death row=null;
   boolean camera=false;
   try{
     var bytes=Codec.encodePrivate(clip);
     row=new Death(UUID.randomUUID(),clip,bytes,System.currentTimeMillis(),when+RETENTION_MS,true,persist);
     camera=clip.pov!=null &&(clip.isOwnRecording() || persist && clip.localOnly());
     if(camera){
       try{
         row.localPov=clip.pov.checkedRecording(bytes);
       } catch(IOException|RuntimeException error){
         log.debug("Real View unavailable",error);
         clip.pov=null;
       }
     }
   } catch(IOException e){
     log.debug("Replay cache failed",e);
   }
   synchronized(gate){
     if(!current()) return;
     String owner=ownerKey;
     if(clip.unconfirmed&&owner!=null&&!owner.equals(playerKey(clip.name))) sameSession=false;
     if(sameSession&&row!=null){
       if(row.delivery==PRIVATE&&sharing()) row.delivery=SENDING;
       if(clip.localOnly()||Codec.eligibleForRelay(clip)) remember(row);
     }
   }
   if(persist&&current()) save(row,camera,clip);
   if(!sameSession||!current()) return;
   if(clip.localOnly()){
     if(clip.unconfirmed&&row!=null) listener.notice("Hardcore loss unconfirmed. Replay kept locally only.");
     return;
   }
   if(sharing()) new Transmission(null,row).encode(clip);
   synchronized(gate){
     if(!current()) return;
     if(row!=null){
       if(notifyReady(row)) enqueue(row,when);
     } else if(autoplay&&!lowOnMemory()&&scene==null
        &&pending.stream().allMatch(Screening::priority)){
       pending.add(new Screening(clip,null,when+RETENTION_MS,false));
     }
   }
 }

 private void save(Death row,boolean camera,ReplayClip clip){
   Entry saved=null;
   String message=null;
   if(row==null) message="Replay save failed.";
   else try{
     saved=store.save(row);
     if(camera&&row.localPov==null) message="HC Kill Cam saved this replay in 3D only.";
   } catch(IOException|UncheckedIOException e){
     log.debug("Local save failed",e);
     message="Save failed. Try starring the replay.";
   }
   synchronized(gate){
     if(!current()) return;
     if(saved!=null){
       listener.ownDeathSaved();
       if(clip.isOwnDeath()) history.save(store,saved,clip,listener::ownDeathSaved);
       var g=group;
       if(g!=null&&clip.groups!=null) for(var room:g.rooms) room.send(saved,clip);
     }
     if(message!=null) listener.notice(message);
   }
 }

 boolean accepts(Upload upload){
   return upload!=null&&ready()&&sending&&relay!=null&&session==upload.session&&mode==upload.mode;
 }

 @RequiredArgsConstructor
 final class Transmission implements IntConsumer{
   final Entry choice;
   final Death original;
   final long owner=accountVersion;
   final boolean sharingEnabled=sending;
   private boolean answered,published;
   private Upload packet;
   private byte[] approved;

   boolean cancel(){ return !published||relay.cancelQueued(this);}

   private boolean authorized(){ return current()&&owner==accountVersion&&currentOwner(choice);}

   void answer(boolean consent){
     synchronized(Engine.this){
       if(answered) return;
       answered=true;
       if(!consent||transfer!=null||!authorized()) return;
       transfer=this;
       if(submit(()->encode(null))) return;
       transfer=null;
     }
     listener.notice("Busy. Try Share again.");
   }

   private void release(){
     synchronized(Engine.this){
       if(transfer!=this) return;
       transfer=null;
     }
     listener.historyChanged();
   }

   private boolean valid(){
     return choice!=null?transfer==this&&current()&&owner==accountVersion
        :accepts(packet) &&(original==null || original.upload==packet);
   }

   private ReplayClip selected(ReplayRelay.Capabilities known){
     if(!authorized()||!canPlay()) return null;
     try{
       var file=store.decode(choice,true,sending,known==null||known.scene);
       approved=file.base;
       if(!sending||choice.pk) file.clip.bank=null;
       return file.clip;
     } catch(IOException|UncheckedIOException e){
       log.debug("Replay read failed",e);
       listener.notice("Replay unreadable. Nothing uploaded.");
       return null;
     }
   }

   void encode(ReplayClip clip){
     boolean started=false;
     try{
       if(!ready()||relay==null) return;
       var known=relay.capabilities;
       if(choice!=null){
         clip=selected(known);
         if(clip==null) return;
       } else if(!sending||!Codec.eligibleForRelay(clip)) return;
       var key=choice!=null?choice.id:original==null?UUID.randomUUID():original.id;
       var data=prepare(clip,mode,session,known,key);
       if(choice==null){
         synchronized(gate){
           if(!accepts(data)) return;
           if(original!=null) original.upload=data;
         }
       } else if(!authorized()) return;
       begin(data);
       started=true;
     } catch(IOException e){
       log.debug("Share preparation failed",e);
       if(current()) complete(Action.FAILED);
     } finally{
       if(!started&&choice!=null) release();
     }
   }

   void begin(Upload data){
     packet=data;
     if(!valid()) return;
     packet.begin(now());
     if(original!=null) delivery(original,null,SENDING);
     poll();
   }

   private void poll(){ if(valid()) advance(packet.next(relay.capabilities,now()));}

   private void advance(Action action){
     if(!valid()) return;
     switch(action){
       case WAIT: schedule(this::poll,POLL_MS,MILLISECONDS); break;
       case RETRY_LATER: schedule(this::send,RETRY_MS,MILLISECONDS); break;
       case SEND: send(); break;
       default: complete(action);
     }
   }

   private void send(){
     synchronized(Engine.this){
       if(!valid() || original!=null && original.expiresAt<=now()) return;
       published=packet.publish(relay,this);
     }
     if(!published) advance(Action.FAILED);
   }

   @Override public void accept(int status){
     schedule(()->{
       if(choice!=null){
         if(status==204){
           complete(Action.SENT);
           return;
         }
         synchronized(Engine.this){
           published=false;
           if(owner!=accountVersion){
             release();
             return;
           }
         }
       }
       if(valid()) advance(packet.response(status));
     },0,MILLISECONDS);
   }

   private void complete(Action action){
     if(choice==null?original==null:transfer!=this) return;
     if(original!=null&&action!=Action.FAILED) original.upload=null;
     try{
       Death row=choice==null?original:choice.live(recent,now(),approved);
       boolean sent=action==Action.SENT;
       delivery(row,choice,sent?SENT:FAILED);
       if(sent && row!=null &&(choice==null || owner==accountVersion)){
         row.upload=null; row.shared=packet.sharedView(row);
         if(row.shared!=null) matchActive(row);
       }
     } catch(IOException e){
       log.debug("Shared camera unavailable",e);
     } finally{
       if(choice!=null) release();
     }
   }
 }

 private void delivery(Death row,Entry choice,Delivery state){
   if(choice==null&&row.delivery==state) return;
   if(row!=null) row.delivery=state;
   if(choice==null &&(row.ownTotal<0 || store==null)){
     listener.deliveryChanged();
     return;
   }
   try{
     if(choice==null){ synchronized(store){ if(store.find(row.id)!=null) store.save(row);} }
     else store.updateOwnDelivery(choice,state);
     listener.ownDeathSaved();
     if(state==FAILED) listener.notice(UPLOAD_FAILED);
   } catch(IOException|UncheckedIOException e){
     if(choice==null) listener.historyChanged();
     log.debug("Upload status write failed",e);
     listener.notice(choice==null?"Cannot save upload status."
        :state==SENT?"Shared. Status not saved."
        :"Upload failed. Your saved replay is still local.");
   }
 }
}

boolean canShare(Entry entry){ return transfer==null&&currentOwner(entry);}

synchronized String codeOwner(long version,ReplayArchiveClient server){
 return version==accountVersion&&ownerKey!=null&&!ownerKey.isBlank()&&clientRevision>0
    &&epoch.ready()&&epoch.store!=null&&server!=null&&server==codes()?ownerKey:null;
}

private boolean currentOwner(Entry entry){
 if(!entry.shareable()||closed||epoch.store==null||epoch.relay==null
    ||!sameSession()||clientRevision<=0
    ||!playerKey(entry.recorderName).equals(ownerKey)) return false;
 Death live=recent.get(entry.id,now());
 return live==null||live.delivery==PRIVATE||live.delivery==FAILED;
}

synchronized Epoch.Transmission offerShare(Entry entry){
 return canShare(entry)?epoch.new Transmission(entry,null):null;
}

private static final String UPLOAD_FAILED=
   "HC Kill Cam upload failed. Your replay is saved locally. Open Death replays and select Try again.";

boolean canRetry(Death entry){
 return entry.delivery==FAILED&&entry.expiresAt>now()&&epoch.accepts(entry.upload);
}

void retry(UUID id){
 if(!submit(()->{
   var entry=recent.get(id,now());
   if(entry!=null&&canRetry(entry)) epoch.new Transmission(null,entry).begin(entry.upload);
   else listener.historyChanged();
 })) listener.historyChanged();
}

private void receive(ReplayRelay.Event event){
 var matcher=announcements;
 var notice=event.notice;
 var death=event.death;
 if(notice!=null){
   if(!regularWorld||!notices) return;
   death=DeathBroadcast.parse(notice.text);
   if(death==null||!death.player.equals(notice.victim)) return;
   listener.announcement(notice);
 } else if(death!=null&&regularWorld) return;
 if(death!=null){
   verify(matcher,matcher.announce(death,event.messageTime,event.time));
   return;
 }

 long deadline=publicDeadline(event.receivedAt,event.time+RETENTION_MS);
 if(deadline<=now()) return;
 try{
   var packet=RealViewPacket.received(event.data);
   var clip=packet.publicClip();
   if(clientRevision>=0 && clip.revision!=clientRevision ||(sources&clip.kind)==0) return;
   var id=event.archiveId>0?new UUID(0,event.archiveId):UUID.randomUUID();
   if(inbox.removed(id)) return;
   var entry=packet.entry(id,clip,event.receivedAt,deadline,false);
   if(entry.kind==HCW){
     cacheIncoming(entry);
     if(!active.current()) return;
     if(regularWorld||!entry.pk) remember(entry);
     if(regularWorld) checkAudience(entry);
     if(!regularWorld||notices)
       verify(matcher,matcher.receive(entry.displayName,entry.pk?clip.name:null,event.time,entry));
   } else checkAudience(entry);
 } catch(IOException e){
   log.debug("Discarded invalid HCW relay replay",e);
 }
}

private void verify(Announcements<Death>matcher,Announcements.Match<Death>match){
 if(match==null||matcher!=announcements) return;
 checkAudience(match.replay,matcher,match.death);
 if(match.also!=null) checkAudience(match.also,matcher,match.death);
}

private void checkAudience(Death entry){ checkAudience(entry,null,null);}

private void checkAudience(Death entry,Announcements<Death>matcher,DeathBroadcast.Death observed){
 if(observed!=null){
   if(entry.pk){
     if(!regularWorld) remember(entry);
   } else {
     entry.confirmOpponent(observed.killer);
     if(primary!=null&&primary.id.equals(entry.id)) primary.confirmOpponent(observed.killer);
     if(pair!=null&&pair.other.id.equals(entry.id)) pair.other.confirmOpponent(observed.killer);
     if(pair!=null&&!eligiblePair()) unpair();
   }
 }

 var run=active;
 if(!run.current()) return;
 boolean regularHcw=observed==null&&entry.kind==HCW;
 long automatic=autoVersion;
 String name=observed==null?entry.displayName:observed.player;
 int total=observed!=null&&entry.filterTotal<=0?observed.totalLevel:max(0,entry.filterTotal);
 listener.acceptsDeath(name,total).thenAccept(pass->{
   if(!Boolean.TRUE.equals(pass)) return;
   submit(()->{
     if(!run.ready()||entry.expiresAt<=now()
         ||(matcher!=null && matcher!=announcements) ||(regularHcw && !regularWorld)) return;
     if(observed!=null&&entry.filterTotal==0&&observed.totalLevel>0&&observed.totalLevel<=3000){
       entry.filterTotal=observed.totalLevel; entry.cacheQueued=false;
     }
     if(!allowed(entry)) return;
     entry.visible=true;
     if(observed==null&&!regularHcw) remember(entry);
     else listener.historyChanged();
     if(notifyReady(entry)&&automatic==autoVersion) enqueue(entry,entry.expiresAt-RETENTION_MS);
   });
 });
}

private static long publicDeadline(long published,long deadline){
 long tick=now(),age=max(0,System.currentTimeMillis()-published);
 return min(deadline,tick+ReplayNames.WEEK_MS-age);
}

private void enqueue(Death entry,long queuedSince){
 if(!autoplay) return;
 int oldest=pending.size()-MAX_PENDING;
 if(oldest>=0&&!pending.get(oldest).priority()) pending.remove(oldest);
 long until=queuedSince+QUEUE_TTL;
 if(entry.remote) until=publicDeadline(entry.receivedAt,until);
 pending.add(new Screening(null,entry,until,false));
}

private final Pacer pacer=new Pacer();
private ScheduledFuture<?>nextPump;

private static final class RasterBuffers{
 final AtomicInteger commands=new AtomicInteger();
 final Resolution resolution;
 private volatile SoftReference<Rasterizer>storage;
 private volatile boolean released;
 private long retryAt=Long.MIN_VALUE;
 private int capacity;

 RasterBuffers(Timeline tape,boolean interactive){
   resolution=interactive?new Resolution():null;
   capacity=capacity(tape,interactive);
   reserve();
 }

 void include(ReplayClip clip){ capacity=max(capacity,capacity(clip.pov,resolution!=null));}

 private Rasterizer reserve(){
   var value=new Rasterizer(capacity,resolution,commands);
   storage=new SoftReference<>(value);
   if(released) storage.clear();
   return value;
 }

 Rasterizer frame(long now){
   if(released) return null;
   var value=storage.get();
   if(value==null){
     if(now<retryAt) return null;
     retryAt=now+MEMORY_RETRY_MS;
     value=reserve();
   } else if(value.rgb.length<capacity){
     storage.clear();
     value=reserve();
   }
   return released?null:value;
 }

 void clear(){
   released=true; storage.clear();
 }

}

private ScheduledFuture<?>schedule(Runnable action,long delay,TimeUnit unit){
 try{
   return closed?null:worker.schedule(action,delay,unit);
 } catch(RejectedExecutionException stopped){
   if(!closed) throw stopped;
   return null;
 }
}

private void pump(){
 long start=System.nanoTime();
 try{
   update(now());
 } catch(IOException invalid){
   screen=null;
   log.debug("Queued replay failed",invalid);
 } catch(OutOfMemoryError exhausted){
   outOfMemory();
 } catch(RuntimeException error){
   log.warn("Replay display failed",error);
   end();
 } finally{
   long delay=pacer.delay(start,System.nanoTime(),playback!=null&&playback.playing);
   nextPump=schedule(this::pump,delay,NANOSECONDS);
 }
}

private void update(long now) throws IOException{
 if(!active.current()) return;
 var relay=active.relay;
 if(relay!=null&&clientRevision!=0) relay.poll(now);
 String removed=relay==null?null:relay.removed;
 if(inbox.moderate(removed)){
   listener.moderated(removed);
   pending.removeIf(Screening::removed);
   if(screen!=null&&screen.removed()) end();
   listener.historyChanged();
 }
 if(now>=sweepAt){
   sweepAt=now+1000;
   recent.expire(now);
   inbox.expire(now);
 }
 if(stalled()){
   if(scene!=null) interrupted();
   return;
 }
 var event=relay==null||clientRevision==0?null:relay.nextEvent();
 if(!active.current()) return;
 if(event==null) announcements.expire(now);
 else receive(event);

 if(screen!=null&&screen.expiresAt<=now) end();
 if(pair!=null && pair.other!=null &&(!available(primary,now) || !available(pair.other,now)))
   unpair();
 pending.removeIf(item->item.expiresAt<=now);
 boolean ready=!pending.isEmpty()&&pending.get(0).enabled();
 if(playback!=null&&playback.expired(now,ready)){
   if(!ready&&playback.start<playback.duration&&listener.loopReplays())
     playback.control('p',0,0,scene,now);
   else end();
 }
 if(scene==null&&ready){
   screen=pending.remove(0);
   screen.open(now);
 }
 if(scene!=null&&playback==null&&now-screen.started>25000) startPlaying(now);
 if(playback!=null) present(now);
}

private boolean segment(Extended full,long now) throws IOException{
 // Keep the clock at the requested frame until its models are ready.
 if(waitStart!=0) playback.sync(waitStart,now);
 int time=playback.time(now),at=full.index(time),target=part==at?full.next(at):at;
 if(at==part||target!=nextPart) waitStart=0;
 if(target==full.length || at==part && (!playback.playing || target-time>2000)) return true;
 if(at!=part&&now<seekAt) return false;
 if(upcoming==null||target!=nextPart){
   var clip=full.read(target);
   clip.revision=scene.clip.revision; nextPart=target;
   upcoming=new ReplayScene(clip);
   load(upcoming,max(12L<<20,MODEL_BUDGET-scene.world.bytes));
 }
 if(at==part) return true;
 if(upcoming.world==null){
   if(waitStart==0) waitStart=now;
   if(now-waitStart>25000) throw new IOException("Replay load timed out");
   return false;
 }
 if(!upcoming.hasPlayerModel()) throw new IOException("Missing model");
 part=at; scene=upcoming;
 upcoming=null; waitStart=0;
 raster.include(scene.clip);
 openScene();
 dirty=true;
 return true;
}

private void present(long now){
 var ext=scene.clip.extended;
 boolean full=ext!=null&&ext.full;
 if(full) try{
   if(!segment(ext,now)) return;
 } catch(IOException|RuntimeException invalid){
   end();
   listener.notice("Replay segment unavailable.");
   return;
 }
 boolean advancing=playback.playing;
 playback.advance(now);
 var resolution=raster.resolution;
 if(resolution!=null&&resolution.update(listener.viewWidth(),!playback.playing,now)) dirty=true;
 if(!advancing&&!dirty&&smoothing==displayedFilter) return;
 var buffers=raster.frame(now());
 if(buffers==null){
   outOfMemory();
   return;
 }
 dirty=false;
 long start=System.nanoTime();
 int time=playback.time(now);
 renderFrame(buffers,full?min(ext.length-1,time):time);
 if(advancing&&playback.finished) playback.finalFrameRendered(now());
 if(resolution!=null) resolution.rendered(now,System.nanoTime()-start);
 if(!screen.shown) screen.firstFrame();
 else if(pair!=null&&pair.visible()&&!pair.played){
   played(pair.other.id,pair.scene.clip);
   pair.played=true;
 }
}

void renderFrame(Rasterizer buffers,int time){
 buffers.smoothing=displayedFilter=smoothing;
 if(pair!=null&&pair.visible()){
   try{
     if(pair.split){
       renderPass(buffers,time,!pair.selected,Pass.COMPANION);
       renderPass(buffers,time,pair.selected,Pass.FOCUS);
     } else renderPass(buffers,time,true,Pass.SINGLE);
     return;
   } catch(RuntimeException|OutOfMemoryError error){
     cameraFailed(error);
   }
   time=max(playback.start,min(time,playback.duration));
 }
 renderPass(buffers,time,false,Pass.SINGLE);
}

private void renderPass(Rasterizer buffers,int time,boolean alternate,Pass pass){
 buffers.pass=pass; buffers.alternate=alternate;
 var partner=pair==null?null:pair.partner(alternate);
 var target=alternate?pair.scene:scene;
 target.renderPixels(buffers,sceneId,time+target.clip.playbackOffset,playback,partner);
 listener.frame(buffers);
}

private void played(UUID id,ReplayClip clip){
 var entry=id==null?null:recent.get(id,now());
 inbox.played(id,clip,entry);
 if(id==null) return;
 pending.removeIf(p->!p.manual && p.entry!=null && (id.equals(p.entry.id) || entry!=null && possible(entry,p.entry)));
}

private synchronized void startPlaying(long now){
 if(playback!=null) return;
 if(closed||!sameSession()||!screen.enabled()){
   end();
   return;
 }
 if(stalled()){
   interrupted();
   return;
 }
 if(!scene.hasPlayerModel()){
   end();
   listener.notice("Player model unavailable. Retry shortly.");
   return;
 }
 playback=new Playback(scene.clip,now,listener.replayStyle());
 dirty=true;
 openScene();
}

private void openScene(){
 scene.clip.stats=Stats.forClip(scene.clip);
 listener.open(sceneId,scene.clip);
}

private void releaseScene(){
 searchJob.set(null);
 query++;
 screen=null; playback=null;
 scene=null; upcoming=null;
 primary=null; pair=null;
 if(raster!=null) raster.clear();
 raster=null;
}

private void end(){
 releaseScene();
 listener.end();
}

private void outOfMemory(){
 allocationFailed();
 interrupted();
}

private boolean stalled(){
 if(scene==null||!raster.released) return lowOnMemory();
 allocationFailed();
 return true;
}

private void interrupted(){
 if(screen!=null) screen.retry();
 end();
 listener.notice(LOW_MEMORY_NOTICE);
}

@Override public synchronized void close(){
 synchronized(gate){
   closed=true;
   leaveGroupSession();
   resetOwner();
   if(epoch.relay!=null) epoch.relay.close();
   recent.close(); capture.close();
   history.close();
   ranker.shutdownNow();
   worker.shutdownNow();
 }
}

final class Assets{
 private final ReplayScene target;
 private final RasterBuffers buffers=raster;
 private final boolean optional;
 final ReplayClip clip;
 final long budget;

 Assets(ReplayScene view,long limit){
   target=view; clip=view.clip;
   optional=view!=scene;
   budget=limit;
 }

 boolean active(){
   return !closed && !buffers.released &&(optional?target==upcoming || isAlternate(target):scene==target);
 }

 boolean ready(ReplayScene.World world){
   return !active()||submit(()->{
     if(!active()) return;
     target.world=world;
     if(target==upcoming) return;
     if(optional) finishAlternate(target);
     else {
       spare=MODEL_BUDGET-world.bytes;
       startPlaying(now());
     }
   });
 }

 boolean exhausted(){
   if(!optional||target==upcoming){
     allocationFailed();
     buffers.clear();
     return true;
   }
   return submit(()->{ if(isAlternate(target)) abandonCamera();},null);
 }
}
}
