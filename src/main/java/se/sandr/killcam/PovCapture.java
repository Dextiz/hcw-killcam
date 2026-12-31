package se.sandr.killcam;

import static java.lang.Math.*;
import static net.runelite.api.gameval.InterfaceID.*;
import static se.sandr.killcam.PovTrack.*;
import static se.sandr.killcam.PovTrack.MENU;
import static se.sandr.killcam.PovSchema.*;
import java.awt.Rectangle;
import java.awt.event.*;
import java.nio.IntBuffer;
import java.util.*;
import lombok.RequiredArgsConstructor;
import net.runelite.api.*;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.gameval.SpriteID.OrbFiller;
import net.runelite.api.gameval.SpriteID.OrbIcon;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.input.MouseAdapter;
import net.runelite.client.input.MouseWheelListener;
import static se.sandr.killcam.PovLayout.*;

@lombok.extern.slf4j.Slf4j
@RequiredArgsConstructor
final class PovCapture extends MouseAdapter implements MouseWheelListener{
 private static final Set<Integer>HIDE=Set.of(BANKPIN_KEYPAD,BANKPIN_SETTINGS,BANKMAIN,BANKSIDE,BANK_DEPOSITBOX,
     TRADEMAIN,TRADECONFIRM,TRADESIDE,GE_OFFERS,GE_OFFERS_SIDE,SHOPMAIN,SHOPSIDE,WORLDMAP);
 private static final Set<Integer>PRIVATE_TABS=Set.of(ACCOUNT,ACCOUNT_SUMMARY_SIDEPANEL,
     FRIENDS,IGNORE,SETTINGS_SIDE,SETTINGS,SIDE_CHANNELS,SIDE_CHANNELS_LARGE,
     CHATCHANNEL_CURRENT,CLANS_SIDEPANEL,CLANS_GUEST_SIDEPANEL,CLANS_CREATION_SIDEPANEL,GIM_SIDEPANEL);
 private static final Prayer[] PRAYERS=Prayer.values();
 private static final Rectangle EMPTY=new Rectangle();
 // These rows are recorded sequentially. Buffer.putPrefix copies the used part before reuse.
 private final IntBuffer sample=IntBuffer.allocate(WIDTHS[MENU]),icons=IntBuffer.allocate(WIDTHS[ICONS]);
 private final int[] targets=new int[WIDTHS[OPTIONS]];
 private int[] inventory=new int[WIDTHS[BAG]];
 private final int[] geometry=new int[SIZE];
 private final PovLayout gameFrame=new PovLayout(geometry);
 private int lastHp=-1,panelX,panelY;
 private final ArrayDeque<Press>presses=new ArrayDeque<>();
 private volatile Gate gate;
 private Buffer buffer=new Buffer();
 final ReplayEffects.Capture effects=new ReplayEffects.Capture();
 private final ReplayCrowdCapture crowd;
 private int downX=-1,downY=-1;
 private final long[] retry=new long[COUNT];
 private final int[] rawOrbs=new int[WIDTHS[STATUS]],status=new int[WIDTHS[STATUS]];
 private final PovNumbers numbers=new PovNumbers();
 private final PovBooks books=new PovBooks();
 private int world=-1,lastGroup=-1,lastPrayer,lastBook=-1;
 private boolean fresh=true,failed,ready;
 private String owner;
 private long nextLayout,nextDots,nextIcons,nextItems,nextMenu,nextHover;

 boolean matches(Player player,int currentWorld){
   return player!=null && owner!=null && world==currentWorld && owner.equals(player.getName());
 }

 Buffer recording(){ return buffer; }

 void itemsChanged(){ fresh=true; }

 boolean ready(){ return ready; }

 private void pause(){
   ready=false;
   fresh=true;
   lastGroup=-1;
   nextDots=nextLayout=nextMenu=nextHover=0;
   crowd.projectiles.suspend();
   effects.suspend();
   block();
 }

 void reset(){
   pause();
   downX=downY=-1;
   buffer.close();
   buffer=new Buffer();
   world=-1;
   owner=null;
   nextItems=nextIcons=0;
   Arrays.fill(retry,0);
   lastHp=-1;
 }

 void suspend(long t){
   pause();
   clearDrag(t);
   buffer.clear(t,POINTER,MENU,OPTIONS,TOOLTIP,HOVER,
       STATUS,DROPS,BUFFS,DOTS,DEST,PANEL,ICONS);
   buffer.put(MINIMAP,t,0,0);
 }

 private void clearHover(long t){
   buffer.clear(t,TOOLTIP,HOVER);
   nextHover=0;
 }

 private void save(int channel,long t,IntBuffer data){
   buffer.putPrefix(channel,t,data.array(),data.position());
 }

 private boolean optional(int channel,long t,Runnable capture){
   if(t<retry[channel]) return false;
   try{
     capture.run();
     return true;
   } catch(RuntimeException|LinkageError unavailable){
     if(channel==DROPS) buffer.clear(t,DROPS,BUFFS);
     else if(channel==MENU) closeMenu(t);
     else buffer.put(channel,t,NONE);
     if(channel==DROPS || channel==STATUS || channel==TOOLTIP) retry[channel]=t+600;
     return false;
   }
 }

 private void block(){
   gate=null;
   synchronized(presses){
     presses.clear();
   }
 }

 @RequiredArgsConstructor
 private static final class Press{
   final int x,y,button;
   final long time;
 }

 @RequiredArgsConstructor
 static final class Gate{
   final Rectangle scene,chat,channels,panel,orbs;
   final long at;
   final boolean fixed;

   boolean active(long t){
     long age=t-at;
     return age>=0 && age<=120;
   }

   boolean contains(int x,int y){
     if(fixed &&(x>=765 || y>=503 || x<519 && y>=scene.y+scene.height)) return false;
     return x>=0
         && y>=0
         && !chat.contains(x,y)
         &&(channels==null || !channels.contains(x,y))
         &&(scene.contains(x,y)
             || panel.contains(x,y)
             || orbs.contains(x,y)
             || fixed
                 &&(x>=516 && y>=4 && y<167
                     || x>=522 && x<763 &&(y>=168 && y<204 || y>=466 && y<502)));
   }
 }

 private void press(MouseEvent e,int button){
   Gate g=gate;
   long now=KillCamRuntime.now();
   if(g==null || e.isConsumed() || !g.active(now)
       || !g.contains(e.getX(),e.getY())) return;
   synchronized(presses){
     if(gate==g && presses.size()<32) presses.add(new Press(e.getX(),e.getY(),button,now));
   }
 }

 @Override public MouseEvent mousePressed(MouseEvent e){
   int button=e.getButton();
   if(button>=MouseEvent.BUTTON1 && button<=MouseEvent.BUTTON3) press(e,button);
   return e;
 }

 @Override public MouseWheelEvent mouseWheelMoved(MouseWheelEvent e){
   int n=e.getWheelRotation();
   if(n!=0) press(e,n<0 ? 4 : 5);
   return e;
 }

 private static Widget visible(Client c,int group){
   Widget w=c.getWidget(group,0);
   return w==null || w.isHidden() ? null : w;
 }

 static boolean privateGroup(int id){ return HIDE.contains(id) || PRIVATE_TABS.contains(id); }

 private static boolean privateWidget(Client c){
   Widget field=c.getFocusedInputFieldWidget();
   if(field!=null && !field.isHidden()) return true;
   var table=c.getComponentTable();
   if(table!=null) for(WidgetNode n : table) if(n!=null){
     Integer id=n.getId();
     if(HIDE.contains(id) || PRIVATE_TABS.contains(id) && visible(c,id)!=null) return true;
   }
   return visible(c,BANKPIN_KEYPAD)!=null;
 }

 void action(Client c,MenuOptionClicked e,long t){
   try{
     Gate g=gate;
     if(g==null || !g.active(t) || e.isConsumed()
         || !matches(c.getLocalPlayer(),c.getWorld()) || c.getGameState()!=GameState.LOGGED_IN || privateWidget(c)) return;
     var p=c.getMouseCanvasPosition();
     if(p==null || !g.contains(p.getX(),p.getY())) return;
     MenuEntry m=e.getMenuEntry();
     int source=group(m);
     if(source<0 || m.getType()==MenuAction.CANCEL) return;
     int v=PovOptions.verb(m.getOption());
     int slot=source==INVENTORY ? m.getParam0() : source==0 ? -1 : m.getParam1()&65535;
     buffer.put(ACTION,t,v,source,item(m,source),slot,p.getX(),p.getY());
     if(source!=0) nextIcons=0;
   } catch(RuntimeException ignored){
     block();
   }
 }

 private static boolean showsMap(Client c,int mode,boolean fixed){
   try{
     Widget map=fixed ? c.getWidget(Toplevel.MINIMAP) : c.getWidget(mode,30);
     return map!=null
         && !map.isHidden()
         && c.getVarbitValue(VarbitID.MINIMAP_STATE)==0
         && c.getVarbitValue(VarbitID.MINIMAP_TOGGLE)==0;
   } catch(RuntimeException unavailable){
     return false;
   }
 }

 void tick(Client c,long t,boolean overReplay){
   try{
     Player player=c.getLocalPlayer();
     String name=c.getGameState()==GameState.LOGGED_IN && player!=null ? player.getName() : null;
     if(name==null || name.isBlank()){
       if(world!=-1) reset();
       else block();
       return;
     }
     int server=c.getWorld();
     if(server!=world || !name.equals(owner)){
       reset();
       world=server;
       owner=name;
     }
     if(privateWidget(c)){
       suspend(t);
       return;
     }
     var pos=player.getLocalLocation();
     int w=c.getViewportWidth(),h=c.getViewportHeight(),vx=c.getViewportXOffset(),vy=c.getViewportYOffset();
     int zoomScale=c.getScale(),cw=c.getCanvasWidth(),ch=c.getCanvasHeight();
     if(c.isStretchedEnabled()){
       java.awt.Dimension size=c.getRealDimensions();
       if(size!=null){
         cw=size.width;
         ch=size.height;
       }
     }
     if(pos==null || !viewport(zoomScale,vx,vy,w,h,cw,ch)){
       suspend(t);
       return;
     }
     int floor=Perspective.getTileHeight(c,pos,player.getWorldLocation().getPlane());
     boolean gpu=c.isGpu();
     float dx=(gpu ? c.getCameraFpX() : c.getCameraX())-pos.getX();
     float dy=(gpu ? c.getCameraFpY() : c.getCameraY())-pos.getY();
     float dz=floor-(gpu ? c.getCameraFpZ() : c.getCameraZ());
     int yaw=gpu ? angle(c.getCameraFpYaw()) : c.getCameraYaw()&16383;
     int pitch=gpu ? angle(c.getCameraFpPitch()) : c.getCameraPitch()&16383;
     if(!Float.isFinite(dx+dy+dz) || pitch>5000
         || abs(dx)>30000 || abs(dy)>30000 || abs(dz)>30000){
       suspend(t);
       return;
     }
     sample.clear().put(round(dx*4)).put(round(dy*4)).put(round(dz*4))
         .put(yaw).put(pitch).put(zoomScale).put(vx).put(vy).put(w).put(h).put(cw).put(ch);
     save(CAM,t,sample);
     boolean fixed=PovProjection.fixed(vx,vy,w,h,cw,ch);
     int mode=c.getTopLevelInterfaceId();
     boolean resizable=!fixed && c.isResized() && supportedLayout(mode);
     boolean supported=fixed || resizable,showMap=supported && showsMap(c,mode,fixed);
     if(supported){
       double zoom=showMap ? c.getMinimapZoom() : 0;
       int scale=zoom>=.25 && zoom<=32 ?(int) round(zoom*256) : 1024;
       buffer.put(MINIMAP,t,c.getCameraYawTarget()&16383,showMap ? scale : 0);
     }
     ready=true;
     effects.tick(buffer,t,c.getGameCycle(),pos.getSceneX(),pos.getSceneY());
     int[] orbSprites=supported ? details(c,player,t,showMap) : null;
     crowd.projectiles.tick(c,buffer,t,player,pos,floor);
     int prayers=0;
     for(int i=0; i<min(32,PRAYERS.length); i++)
       if(c.isPrayerActive(PRAYERS[i])) prayers|=1<<i;
     int book=c.getVarbitValue(VarbitID.SPELLBOOK);
     Widget selected=c.isWidgetSelected() ? c.getSelectedWidget() : null;
     int id=selected==null ? -1 : selected.getId(),hp=c.getBoostedSkillLevel(Skill.HITPOINTS);
     sample.clear().put(hp).put(c.getRealSkillLevel(Skill.HITPOINTS))
         .put(c.getBoostedSkillLevel(Skill.PRAYER)).put(c.getRealSkillLevel(Skill.PRAYER))
         .put(c.getEnergy()).put(c.getVarpValue(VarPlayerID.SA_ENERGY))
         .put(c.getVarpValue(VarPlayerID.OPTION_RUN)).put(c.getVarpValue(VarPlayerID.SA_ATTACK))
         .put(prayers).put(c.getVarbitValue(VarbitID.QUICKPRAYER_ACTIVE)).put(book)
         .put(id>>>16==MAGIC_SPELLBOOK ? id&65535 : -1)
         .put(id>>>16==INVENTORY ? selected.getIndex() : -1)
         .put(c.getVarpValue(VarPlayerID.COM_MODE)).put(c.getVarpValue(VarPlayerID.OPTION_NODEF))
         .put(c.getVarpValue(VarPlayerID.LASTCASTSPELL));
     save(VITAL,t,sample);
     var destination=showMap ? c.getLocalDestinationLocation() : null;
     if(destination==null) buffer.put(DEST,t,NONE);
     else buffer.put(DEST,t,destination.getX()-pos.getX(),destination.getY()-pos.getY());
     int tab=0;
     Widget root=null;
     for(int group : TABS) if((root=visible(c,group))!=null){
       tab=group;
       break;
     }
     if(root==null &&(root=visible(c,QUESTLIST))!=null) tab=QUESTLIST;
     boolean switched=tab!=lastGroup;
     if(fresh || t>=nextItems || tab==COMBAT_INTERFACE && switched){
       var all=KillCamRuntime.captureItems(c);
       if(all!=null){
         if(all.inventory!=null){
           inventory=all.inventory;
           buffer.put(BAG,t,inventory);
         }
         if(all.equipment!=null) buffer.put(GEAR,t,all.equipment);
       }
       nextItems=t+400;
       fresh=false;
     }
     if(root==null) root=visible(c,LOGOUT);
     Rectangle panel=root!=null ? root.getBounds() : EMPTY;
     sample.clear().put(tab==QUESTLIST ? 0 : tab).put(panel.x).put(panel.y).put(panel.width).put(panel.height)
         .put(c.isResized() ? 1 : 0);
     save(PANEL,t,sample);
     if(resizable &&(nextLayout<=t || switched || hp!=lastHp || mode!=geometry[0]
         || c.getMouseCurrentButton()!=0 || cw!=geometry[1] || ch!=geometry[2])){
       gameFrame.read(c,mode,cw,ch,orbSprites);
       if(gameFrame.available() && validLayout(geometry)) buffer.put(LAYOUT,t,geometry);
       nextLayout=t+80;
       lastHp=hp;
     } else if(!resizable) nextLayout=0;
     if(switched || prayers!=lastPrayer || book!=lastBook || t>=nextIcons
         || panelX!=panel.x || panelY!=panel.y){
       panelX=panel.x;
       panelY=panel.y;
       icons.clear();
       if(tab==QUESTLIST) PovQuests.read(c,panel,icons);
       else if(tab==PRAYERBOOK || tab==MAGIC_SPELLBOOK || tab==COMBAT_INTERFACE)
         collect(root,tab,panel,0);
       save(ICONS,t,icons);
       lastGroup=tab;
       lastPrayer=prayers;
       lastBook=book;
       nextIcons=t+150;
     }
     if(overReplay){
       block();
       clearDrag(t);
       buffer.put(POINTER,t,NONE);
       closeMenu(t);
       clearHover(t);
       return;
     }
     Widget chat=visible(c,CHATBOX),orbs=visible(c,ORBS);
     Rectangle mask=chat==null ? null : chat.getBounds();
     if(chat==null || mask.width>cw*.85 && mask.height>ch*.6)
       mask=new Rectangle(0,max(0,ch-165),min(cw,520),165);
     Rectangle channels=null;
     if(fixed && h==PovProjection.EXPANDED_HEIGHT){
       Widget text=c.getWidget(Chatbox.CHATAREA);
       int top=text!=null && text.isHidden() ? vy+h : ReplayResolution.FIXED_H;
       mask=new Rectangle(0,top,519,ch-top);
     }
     if(resizable &&(gameFrame.shows(CHAT) || gameFrame.shows(CHANNELS))){
       mask=gameFrame.bounds(CHAT);
       channels=gameFrame.bounds(CHANNELS);
     }
     readInput(c,t,tab,new Gate(new Rectangle(vx,vy,w,h),mask,channels,
         panel,orbs==null ? EMPTY : orbs.getBounds(),t,fixed));
   } catch(RuntimeException|LinkageError error){
     suspend(t);
     if(!failed){
       failed=true;
       log.debug("Skipped an unavailable Real View layer",error);
     }
   }
 }

 private void readInput(Client c,long t,int tab,Gate g){
   gate=g;
   synchronized(presses){
     while(!presses.isEmpty()){
       Press press=presses.removeFirst();
       if(t-press.time<=150 && g.contains(press.x,press.y)){
         buffer.put(CLICKS,press.time,press.x,press.y,press.button);
         if(press.button==1){
           downX=press.x;
           downY=press.y;
         }
       }
     }
   }
   var point=c.getMouseCanvasPosition();
   boolean allowed=point!=null && g.contains(point.getX(),point.getY()),menu=c.isMenuOpen();
   if(allowed) buffer.put(POINTER,t,point.getX(),point.getY(),c.getMouseCurrentButton());
   else buffer.put(POINTER,t,NONE);
   if(allowed && tab==INVENTORY && !menu){
     try{ drag(c,t,g.panel); }
     catch(RuntimeException|LinkageError unavailable){ clearDrag(t); }
   } else clearDrag(t);
   if(!allowed || menu || c.isDraggingWidget()) clearHover(t);
   else if(t>=nextHover){
     optional(TOOLTIP,t,() -> books.read(c,buffer,t,tab,icons.array(),icons.position(),
         point.getX(),point.getY()));
     optional(HOVER,t,() -> hover(c,t));
     nextHover=t+40;
   }
   if(!menu){
     closeMenu(t);
     nextMenu=0;
   } else if(t>=nextMenu){
     optional(MENU,t,() -> menu(c,t,g));
     nextMenu=t+60;
   }
 }

 private static boolean worldAction(MenuAction action){
   String n=action.name();
   return action==MenuAction.WALK
       || n.startsWith("NPC_")
       || n.startsWith("PLAYER_")
       || n.startsWith("GROUND_ITEM_")
       || n.startsWith("GAME_OBJECT_")
       || n.startsWith("EXAMINE_") && !n.equals("EXAMINE_ITEM")
       || n.startsWith("WIDGET_TARGET_ON_") && !n.endsWith("WIDGET")
       || n.startsWith("ITEM_USE_ON_") && !n.endsWith("ITEM");
 }

 private static int group(MenuEntry e){
   var type=e==null ? null : e.getType();
   if(type==null) return -1;
   if(worldAction(type) || type==MenuAction.CANCEL) return 0;
   int id=e.getParam1()>>>16;
   return id==ORBS || tab(id) ? id : -1;
 }

 private static int item(MenuEntry e,int group){
   if(group!=INVENTORY && group!=WORNITEMS) return 0;
   int id=e.getItemId();
   return between(id,1,ReplayItems.MAX_ID) ? id : 0;
 }

 private void hover(Client c,long t){
   var menu=c.isMouseoverTextEnabled() ? c.getMenu() : null;
   var entries=menu==null ? null : menu.getMenuEntries();
   if(entries!=null && entries.length>=2){
     var top=entries[entries.length-1];
     int source=group(top),verb=source<0 ? 0 : PovOptions.verb(top.getOption());
     if(verb>0 && top.getType()!=MenuAction.CANCEL){
       int[] hover=sample.array();
       hover[0]=verb;
       hover[1]=min(510,entries.length-2);
       hover[2]=level(c.getLocalPlayer());
       target(c,top,source,item(top,source),hover,3);
       buffer.putPrefix(HOVER,t,hover,WIDTHS[HOVER]);
       return;
     }
   }
   buffer.put(HOVER,t,NONE);
 }

 private void menu(Client c,long t,Gate gate){
   var menu=c.getMenu();
   if(menu==null || !gate.contains(menu.getMenuX()+menu.getMenuWidth()/2,menu.getMenuY())){
     closeMenu(t);
     return;
   }
   var entries=menu.getMenuEntries();
   int[] m=sample.array();
   m[0]=menu.getMenuX();
   m[1]=menu.getMenuY();
   m[2]=menu.getMenuWidth();
   m[3]=menu.getMenuHeight();
   m[4]=max(0,min(c.getMenuScroll(),entries.length));
   targets[0]=level(c.getLocalPlayer());
   int n=5,top=entries.length-1-m[4];
   int visible=m[3]>=37 ? min(16,(m[3]-22)/15) : 16;
   for(int i=top; i>=0 && i>top-visible; i--){
     var e=entries[i];
     if(e==null) continue;
     int source=group(e),verb=PovOptions.verb(e.getOption());
     if(source<0 || verb==0) continue;
     m[n]=verb;
     m[n+1]=source;
     m[n+2]=item(e,source);
     target(c,e,source,m[n+2],targets,n-4);
     n+=3;
   }
   if(n==5) closeMenu(t);
   else {
     buffer.putPrefix(MENU,t,m,n);
     buffer.putPrefix(OPTIONS,t,targets,n-4);
   }
 }

 private void closeMenu(long t){ buffer.clear(t,MENU,OPTIONS); }

 private static int level(Actor a){
   if(a==null) return 0;
   int level=a.getCombatLevel();
   return between(level,1,65535) ? level : 0;
 }

 private void target(Client c,MenuEntry e,int source,int item,int[] v,int n){
   MenuAction type=e.getType();
   String action=type.name();
   int kind=PovSchema.EMPTY,id=0,level=0;
   if(source==MAGIC_SPELLBOOK || source==PRAYERBOOK){
     kind=source==PRAYERBOOK ? PovSchema.PRAYER : SPELL;
     id=e.getParam1()&65535;
   } else if(item>0){
     kind=ITEM;
     id=item;
   } else if(action.startsWith("PLAYER_") || action.endsWith("_ON_PLAYER")){
     Player p=e.getPlayer();
     if(p!=null){
       kind=PERSON;
       id=crowd.key(p);
       level=level(p);
     }
   } else if(action.startsWith("NPC_") || action.endsWith("_ON_NPC")
       || type==MenuAction.EXAMINE_NPC){
     NPC npc=e.getNpc();
     if(npc!=null){
       var composition=npc.getTransformedComposition();
       kind=MONSTER;
       id=composition==null ? npc.getId() : composition.getId();
       level=level(npc);
     }
   } else if(action.startsWith("GAME_OBJECT_") || action.endsWith("_ON_GAME_OBJECT")
       || type==MenuAction.EXAMINE_OBJECT){
     kind=OBJECT;
     id=e.getIdentifier();
     if(between(id,0,0xfffff)){
       var def=c.getObjectDefinition(id);
       if(def!=null && def.getImpostorIds()!=null){
         var current=def.getImpostor();
         if(current!=null) id=current.getId();
       }
     }
   } else if(action.startsWith("GROUND_ITEM_") || action.endsWith("_ON_GROUND_ITEM")
       || type==MenuAction.EXAMINE_ITEM_GROUND){
     kind=ITEM;
     id=e.getIdentifier();
   }
   if(!valid(kind,id,level)) kind=id=level=0;
   v[n]=kind;
   v[n+1]=id;
   v[n+2]=level;
 }

 private void clearDrag(long t){
   downX=downY=-1;
   buffer.put(DRAG,t,NONE);
 }

 private void drag(Client c,long t,Rectangle panel){
   var w=c.isDraggingWidget() ? c.getDraggedWidget() : null;
   if(w!=null && w.getId()>>>16==INVENTORY){
     int slot=w.getIndex(),id=w.getItemId();
     if(between(slot,0,27) && between(id,1,ReplayItems.MAX_ID) && inventory[2*slot]==id){
       int dx=panel.x+34+42*(slot%4)-downX;
       int dy=panel.y+23+36*(slot/4)-downY;
       if(abs(dx)>20 || abs(dy)>18) dx=dy=0;
       buffer.put(DRAG,t,slot,id,dx,dy);
       return;
     }
   }
   buffer.put(DRAG,t,NONE);
 }

 private void orbs(Client c,long t){
   orbSprites(c,rawOrbs,0);
   System.arraycopy(rawOrbs,0,status,0,status.length);
   if(status[0]==0){
     int poison=c.getVarpValue(VarPlayerID.POISON);
     if(poison>0)
       status[0]=poison>=1_000_000 ? OrbFiller.HITPOINTS_VENOM : OrbFiller.HITPOINTS_POISON;
   }
   if(status[5]==0 && c.getVarbitValue(VarbitID.STAMINA_ACTIVE)>0)
     status[5]=OrbIcon.RUN_ICON_SLOWED_DEPLETION;
   buffer.put(STATUS,t,status);
 }

 private int[] details(Client c,Player player,long t,boolean showMap){
   boolean sampled=optional(STATUS,t,() -> orbs(c,t));
   optional(DROPS,t,() -> numbers.read(c,buffer,t));
   if(!showMap){
     buffer.put(DOTS,t,NONE);
     nextDots=0;
   } else if(t>=nextDots){
     boolean recorded=optional(DOTS,t,() -> crowd.recordDots(player.getTeam(),buffer,t));
     nextDots=t+(recorded ? 200 : 1000);
   }
   return sampled ? rawOrbs : null;
 }

 static final String[] STYLES=PovLabels.load("styles",44);

 // The wire reserves -1 for the special attack bar and -2 down for known captions.
 private static int style(Widget w,int id){
   if(id==CombatInterface._0_TEXT || id==CombatInterface._1_TEXT
       || id==CombatInterface._2_TEXT || id==CombatInterface._3_TEXT){
     String caption=w.getText();
     for(int i=0; i<STYLES.length; i++)
       if(STYLES[i].equalsIgnoreCase(caption)) return -2-i;
   }
   return 0;
 }

 private void collect(Widget w,int group,Rectangle limit,int depth){
   if(w==null || w.isSelfHidden() || depth>5 || icons.remaining()<6) return;
   int widget=w.getId();
   if(widget>>>16!=group || PovBooks.tooltip(widget)) return;
   boolean combat=group==COMBAT_INTERFACE;
   int type=w.getType(),id=type==5 ? max(0,w.getSpriteId()) : 0;
   if(combat && type==4) id=style(w,widget);
   if(combat && type==3 && widget==CombatInterface.SP_EMPTY) id=-1;
   if(id!=0 && id<65536){
     Rectangle b=w.getBounds();
     if(b.width<=(combat ? 190 : 60) && b.height<=60 && limit.intersects(b))
       icons.put(id).put(b.x).put(b.y).put(b.width).put(b.height).put(widget&65535);
   }
   if(type==0){
     children(w.getStaticChildren(),group,limit,depth);
     children(w.getChildren(),group,limit,depth);
   }
 }

 private void children(Widget[] widgets,int group,Rectangle limit,int depth){
   if(widgets!=null) for(Widget child : widgets) collect(child,group,limit,depth+1);
 }

 static int angle(float radians){ return round(radians*(float)(8192/PI))&16383; }
}
