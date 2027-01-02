package se.sandr.killcam;

import static java.awt.Color.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.*;
import java.util.*;
import java.util.List;
import java.util.function.*;
import net.runelite.api.Client;
import net.runelite.client.game.*;
import net.runelite.client.input.KeyListener;
import net.runelite.client.input.MouseListener;
import net.runelite.client.input.MouseWheelListener;
import net.runelite.client.ui.overlay.*;
import static java.lang.Math.*;
import static java.awt.RenderingHints.*;
import static java.awt.event.MouseEvent.*;
import static se.sandr.killcam.HudPaint.*;
import static se.sandr.killcam.PlayerWindow.Action.*;
import static se.sandr.killcam.Rasterizer.Pass.*;

final class PlayerWindow extends Overlay implements KeyListener,MouseListener,MouseWheelListener{
static final int WIDTH=708,HEIGHT=408;
private static final int TOP=28,BAR=30,TRIM=TOP+BAR,PAD=7,INFO_WIDTH=146;
private static final Font TITLE=BOLD.deriveFont(24f);
private static final Color CREAM=new Color(0xffefd7),SAND=new Color(0xb5a991),AUTHOR=new Color(0xe4be73);

interface Controls{ void send(int scene,char operation,int a,int b);}

enum Action{
 REAL(Playback.REAL_VIEW),FREE(Playback.REPLAY_3D),PK(Playback.PK_CAM),
 DEATH(Playback.DEATH_CAM),SPLIT(Playback.SPLIT_SCREEN),
 INFO,TOGGLE,EDIT,SAVE,CLOSE,HELP,PLAY,LEFT,RIGHT,SEEK,MUTE,VOLUME,RESIZE,CAMERA,NOTICE,MOVE,RESET,TAB,LOOT,INSPECT,BLOCK;

 final int view;
 Action(){ this(0);}
 Action(int view){ this.view=view;}
}

private static final class Frame{
 BufferedImage image,minimap;
 Targets targets;
 int time,flags,hp,maximum;
 long clock;
 boolean fresh;

 void copy(Rasterizer source,int time,long version){
   int w=source.width,h=source.height;
   if(image==null||image.getWidth()!=w||image.getHeight()!=h)
     image=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
   int[] pixels=((DataBufferInt) image.getRaster().getDataBuffer()).getData();
   System.arraycopy(source.rgb,0,pixels,0,w*h);
   Targets spare=targets;
   if(spare==null||spare.pixels.length<source.rgb.length) spare=new Targets(source.rgb.length);
   targets=source.targets; source.targets=spare;
   flags=source.flags; this.time=time;
   minimap=source.minimap; hp=source.hp;
   maximum=source.maximum; clock=version;
   fresh=true;
 }
}

final class Track{
 final ReplayClip clip;
 final ProfileCard card;
 final Hud hud;
 final boolean pk;
 final Rectangle panel=new Rectangle(),world=new Rectangle();
 Frame front=new Frame(),back=new Frame();
 boolean seen;

 Track(ReplayClip clip){
   this.clip=clip;
   pk=clip.pkVictim!=null;
   hud=clip.hasRealView()?new Hud(clip):null;
   card=hud!=null?hud:new ProfileCard(clip);
 }

 void flip(){
   Frame previous=front;
   front=back; back=previous;
   world.setSize(0,0);
 }

 boolean recorded(){ return hud!=null &&(front.flags&4)!=0;}

 void paint(Graphics2D g,long now){
   int w=renderWidth,x=body.x+(second==null||pk?0:w);
   panel.setBounds(x,body.y,w,body.height);
   Frame frame=front;
   if(frame.image==null||panel.isEmpty()||!visible(g,panel)) return;
   var sample=recorded()?clip.pov.sample(frame.time):null;
   world.setBounds(panel);
   if(sample!=null) Hud.viewport(world,sample);
   boolean visible=!world.isEmpty()&&visible(g,world);
   g.setRenderingHint(KEY_INTERPOLATION,VALUE_INTERPOLATION_BILINEAR);
   g.drawImage(frame.image,world.x,world.y,world.width,world.height,null);
   var layer=frame.targets;
   if(visible&&!layer.labels.isEmpty()){
     var overlay=layer(g,world);
     try{
       float ratio=(float)world.width/layer.width,scale=Rasterizer.clamp(ratio,.75f,4);
       int nearest=round(scale);
       if(abs(scale-nearest)<=nearest*.125f) scale=nearest;
       overlay.scale(scale,scale);
       overlay.setRenderingHint(KEY_INTERPOLATION,VALUE_INTERPOLATION_BICUBIC);
       layer.placed.clear(); layer.hideLoot=hideLoot;
       for(var label:layer.labels) label.paint(overlay,ratio/scale);
     } finally{ overlay.dispose();}
   }
   g.setRenderingHint(KEY_INTERPOLATION,VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
   if(sample!=null) hud.paint(g,panel,sample,frame.minimap);
   if(second!=null){
     String health=frame.maximum>0?"   "+frame.hp+"/"+frame.maximum:"";
     g.setFont(COMPACT);
     String role=pk?"PK":"Death",label=role+"  "+clip.name+health;
     if(width(g,label)+10>w) label=role;
     fill(g,SHADOW,x,panel.y,width(g,label)+10,18);
     text(g,label,x+5,panel.y+14,LIGHT);
   }
   if(!visible) return;
   if(frame.fresh&&this==focus&&effects!=null&&!scrubbing()&&frame.clock==clock)
     effects.present(frame.time,playing,now);
   frame.fresh=false;
   if(!seen&&menu!=GUIDE&&viewed!=null&&clip.playedId!=null){
     seen=true;
     viewed.accept(clip.playedId);
   }
 }

 List<String>inspect(Point mouse){
   if(card.contains(mouse)) return card.inspect(mouse,front.time);
   if(recorded()){
     var lines=hud.inspect(mouse.x-panel.x,mouse.y-panel.y,front.time);
     if(lines!=null) return lines;
   }
   if(!world.contains(mouse)) return List.of();
   return front.targets.inspect(mouse,world,front.image.getWidth(),front.image.getHeight(),clip,front.time,menuInk);
 }
}

private final Supplier<Dimension>size;
private final Consumer<Point>saveLocation;
private final IntConsumer saveArea;
private final Controls commands;
private Consumer<UUID>viewed;
private IntConsumer saveVolume;
private Consumer<Boolean> saveLoot;
private boolean hideLoot;
private volatile int renderWidth,volume=100;
private volatile Effects.Timeline effects;
private Camera camera;
private Track primary,alternate,focus,second,queued,pending;
private int scene,start,end,time,duration,audible=100;
private int trimStart,trimEnd;
private boolean closed,playing,fixed,dragged;
private long clock,opened;
private double area;
private Point location;

PlayerWindow(Supplier<Dimension>size,Point location,Consumer<Point>move,IntConsumer resize,Controls commands){
 this.size=size; this.location=location;
 this.saveLocation=move; this.saveArea=resize;
 this.commands=commands;
 setLayer(OverlayLayer.ALWAYS_ON_TOP);
 setPosition(OverlayPosition.DYNAMIC);
 setMovable(false);
 setPriority(Overlay.PRIORITY_HIGHEST);
}

int viewWidth(){ return renderWidth;}
int replayVolume(){ return volume;}
Effects.Timeline effects(){ return effects;}
synchronized void setFixed(boolean value){ fixed=value;}
synchronized void onViewed(Consumer<UUID>listener){ viewed=listener;}
synchronized void onVolume(IntConsumer save){ saveVolume=save;}
synchronized void groundItems(boolean hidden,Consumer<Boolean> save){ hideLoot=hidden; saveLoot=save;}
synchronized void setReplayArea(int percent){ area=bound(percent,0,100);}

synchronized void camera(Camera value,boolean enabled){
 camera=value; camera.enabled=enabled;
 if(!enabled) camera.cancel();
}

synchronized void restoreCameraLocation(Point p){ if(camera!=null) camera.restore(p);}

synchronized void setReplayVolume(boolean enabled,int level){
 if(sound(drag)) drag=BLOCK;
 audible=bound(level,1,100);
 volume=enabled?audible:0;
}

private static boolean sound(Action a){ return a==VOLUME||a==MUTE;}

private boolean current(Track view){ return view!=null &&(view==primary || view==alternate);}

synchronized void setProfile(Track view,BufferedImage skill,BufferedImage boss){
 if(!current(view)) return;
 view.card.icons[0]=skill; view.card.icons[1]=boss;
}

synchronized void setCoinIcon(Track view,BufferedImage coins){
 if(current(view)) view.card.icons[2]=coins;
}

synchronized boolean loadItems(Track view,SpriteManager sprites,ItemManager items,Client client){
 if(!current(view)) return true;
 int count=client.getItemCount();
 boolean ready=view.card.load(sprites,items,count);
 return (view.hud==null || view.hud.options.load(client,count)) && ready;
}

synchronized Track open(int id,ReplayClip clip){
 if(closed) return null;
 if(primary!=null&&clip.extended!=null&&clip.extended==primary.clip.extended){
   time+=clip.playbackOffset-primary.clip.playbackOffset;
   queued=pending=null;
   dismiss();
 } else {
   end();
   playing=true; time=clip.firstTime;
 }
 scene=id;
 primary=new Track(clip);
 if(focus!=null){
   primary.card.tab=focus.card.tab; primary.card.open=focus.card.open;
   primary.card.minimized=focus.card.minimized; primary.seen=focus.seen;
 }
 select(primary,null,time);
 return primary;
}

synchronized Track perspective(int id,ReplayClip clip){
 if(primary==null||scene!=id) return null;
 if(alternate!=null){
   if(focus==alternate||second!=null) select(primary,null,time);
   queued=pending=null;
   primary.world.setSize(0,0);
   primary.front.image=null;
   dismiss();
   cancel();
   buttons.clear();
 }
 alternate=clip==null?null:new Track(clip);
 return alternate;
}

private void select(Track main,Track side,int at){
 if(focus!=main){
   if(effects!=null) effects.stop();
   focus=main;
   var pov=main.clip.pov;
   effects=pov==null||pov.total(Timeline.SOUND)==0?null:new Effects.Timeline(main.clip,at);
 }
 second=side;
 ReplayClip clip=main.clip,other=side==null?clip:alternate.clip;
 duration=max(1,primary.clip.endTime());
 start=primary.clip.startWith(other)+clip.playbackOffset;
 end=primary.clip.endWith(other)+clip.playbackOffset;
 var extra=clip.extended;
 if(extra!=null&&extra.full){
   duration=extra.length; start=clip.playbackOffset;
   end=start+duration;
 } else if(effects!=null) effects.range(start,end);
}

synchronized void end(){
 if(effects!=null) effects.stop();
 effects=null;
 primary=alternate=focus=second=pending=queued=null;
 renderWidth=0; trimEnd=0;
 opened=0;
 box.setSize(0,0);
 body.setSize(0,0);
 buttons.clear();
 dismiss();
 if(drag!=NOTICE) cancel();
}

synchronized void close(){
 focusLost();
 end();
 closed=true; camera=null;
 viewed=null; saveVolume=null;
 saveLoot=null;
}

// A pair reaches the screen only after both passes agree on time and command generation.
synchronized void frame(Rasterizer source){
 if(primary==null||source.id!=scene) return;
 var track=source.alternate?alternate:primary;
 var pass=source.pass;
 if(track==null || pass!=SINGLE && alternate==null) return;
 long version=source.pendingClockCommands.get()==0?clock:-1;
 int time=source.time&65535;
 if(pass==FOCUS &&(pending==null || pending==track
    ||pending.back.time-pending.clip.playbackOffset!=time-track.clip.playbackOffset
    ||pending.back.clock!=version)){
   pending=null;
   return;
 }
 track.back.copy(source,time,version);
 queued=pass==COMPANION?null:track;
 if(pass!=FOCUS) pending=pass==COMPANION?track:null;
}

private void command(char op,int a,int b){
 if(op=='t'||op=='p'){
   clock++;
   if(effects!=null) effects.control(op,a,playing,time);
 }
 commands.send(scene,op,op=='t'?a-focus.clip.playbackOffset:a,b);
}

private final Rectangle box=new Rectangle(),body=new Rectangle(),popup=new Rectangle();
private final EnumMap<Action,Rectangle>buttons=new EnumMap<>(Action.class);
private Point mouse,menuOrigin;
private List<String>menu=List.of();
private final Map<Integer,Color>menuInk=new HashMap<>();
private int first;
private static final List<String>GUIDE=List.of(Labels.load("controls",14));

private double aspect(){
 if(second!=null) return 2*765.0/503;
 if(focus.recorded()){
   int[] camera=focus.clip.pov.at(Timeline.CAM,focus.front.time);
   if(camera.length>=12&&camera[10]>0&&camera[11]>0) return camera[10]/(double)camera[11];
 }
 return WIDTH/(double)HEIGHT;
}

private void position(Dimension canvas){
 double ratio=aspect();
 int limit=min(canvas.width,(int)((canvas.height-TRIM)*ratio));
 double half=TRIM*ratio/2;
 double desired=area==0?second!=null?1540:focus.recorded()?765:fixed?WIDTH/2:WIDTH
    :sqrt(half*half+area*.01*canvas.width*canvas.height*ratio)-half;
 int w=bound(max(168,(int)round(desired)),1,limit);
 int h=min(canvas.height,TRIM+(int)round(w/ratio));
 Point at=location!=null?location:new Point(canvas.width-w-6,6);
 Camera.place(box,at,canvas,w,h);
 body.setBounds(box.x,box.y+TOP,w,h-TRIM);
 renderWidth=second!=null?w/2:w;
}

@Override public synchronized Dimension render(Graphics2D graphics){
 if(primary==null &&(camera==null || !camera.visible())) return null;
 Dimension canvas=size.get();
 Graphics2D g=(Graphics2D) graphics.create();
 try{
   g.translate(-getBounds().x,-getBounds().y);
   g.clipRect(0,0,canvas.width,canvas.height);
   g.setRenderingHint(KEY_INTERPOLATION,VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
   if(primary!=null&&canvas.width>0&&canvas.height>TRIM){
     if(queued!=null &&(body.isEmpty() || visible(g,body))){
       if(focus!=queued||second!=pending){
         select(queued,pending,queued.back.time);
         dismiss();
         cancel();
       }
       focus.flip();
       if(second!=null) second.flip();
       queued=pending=null;
       if(!scrubbing()){
         time=focus.front.time;
         playing=(focus.front.flags&1)!=0;
       }
     }
     position(canvas);
     if(visible(g,box)){
       long now=KillCamRuntime.now();
       if(opened==0&&focus.front.image!=null) opened=now;
       fill(g,BLACK,box.x,box.y,box.width,box.height);
       focus.paint(g,now);
       if(second!=null) second.paint(g,now);
       focus.card.paint(g,focus.panel,mouse,focus.front.time,second==null?0:18,hideLoot);
       if(opened!=0&&now-opened<240)
         fill(g,new Color(0,0,0,(int)max(0,min(190,190-(now-opened)*190/240))),
             body.x,body.y,body.width,body.height);
       bars(g);
     }
     drawMenu(g,canvas);
     getBounds().setLocation(box.getLocation());
   }
   if(camera!=null) camera.draw(g,canvas,box,mouse);
   return primary==null?null:box.getSize();
 } finally{ g.dispose();}
}

private int button(Graphics2D g,Action action,int x,int w){ return button(g,action,x,w,"",false);}

private int button(Graphics2D g,Action action,int x,int w,String label,boolean active){
 int next=x+w;
 if(w<1) return next;
 boolean top=action.ordinal()<=CLOSE.ordinal();
 int y=top?box.y:body.y+body.height,h=top?TOP:BAR;
 var r=new Rectangle(x,y,w,h);
 buttons.put(action,r);
 boolean hot=drag==action || mouse!=null && r.contains(mouse);
 int cx=x+w/2,cy=y+h/2;
 Color ink=hot?WHITE:active?LIGHT:IVORY;
 if(action==INFO){
   fill(g,SHADOW,x+1,y+1,w-2,h-2);
   if(w==INFO_WIDTH){
     var title=layer(g,r);
     title.setFont(BOLD);
     fontText(title,label,26,16,hot?LIGHT:CREAM,true);
     title.setFont(SMALL);
     fontText(title,"Dextiz",fontText(title,"by ",38,27,SAND,true),27,AUTHOR,true);
     title.dispose();
   } else {
     g.setFont(TITLE);
     centered(g,label,cx-12,cy+9,hot?LIGHT:IVORY);
   }
   int arrow=x+w-13;
   keycap(g,arrow-10,cy-10,20,20,false,hot,false);
   g.setColor(hot?YELLOW:GOLD);
   for(int i=0;i<6;i++){
     if(focus.card.open) g.fillRect(arrow-5+i,cy-2+i,11-2*i,1);
     else g.fillRect(arrow-2+i,cy-5+i,1,11-2*i);
   }
   g.setFont(COMPACT);
 } else if(action==RESIZE){
   int right=x+w-3,bottom=y+h-3;
   for(int d=3; d<=11; d+=4) line(g,hot?LIGHT:LIP,right-d,bottom,right,bottom-d);
 } else if(action==SEEK||action==VOLUME){
   int span=max(1,w-2*PAD),from=x+PAD;
   boolean seek=action==SEEK;
   var clip=focus.clip;
   int offset=clip.playbackOffset,low=from+(seek?progress(span,start-offset):0);
   int head=from+(seek?progress(span,time-offset):span*volume/100);
   inset(g,from-2,cy-5,span+5,11,BLACK,SHADOW,LIP);
   int high=from+(seek?progress(span,end-offset):span);
   fill(g,PRESSED,low,cy-3,high-low+1,7);
   fill(g,GOLD,low,cy-3,head-low,6);
   fill(g,LIGHT,low,cy-3,head-low,1);
   for(int i=-7;i<=7;i++){
     int d=7-abs(i);
     line(g,BLACK,head-d,cy+i,head+d,cy+i);
     if(d>0) line(g,GOLD,head-d+1,cy+i,head+d-1,cy+i);
     if(d>2) line(g,hot?WHITE:LIGHT,head-d+3,cy+i,head+d-3,cy+i);
   }
   if(seek&&clip.extended!=null&&clip.extended.full){
     if(drag==SEEK) centered(g,stamp(time-offset),bound(head,box.x+36,box.x+box.width-36),y-6,WHITE);
     int death=clip.extended.death;
     if(death>=0) fill(g,RED,from+progress(span,death),cy-5,2,11);
     if(trimEnd>0){
       int left=from+progress(span,trimStart),right=from+progress(span,trimEnd);
       fill(g,SHADOW,from,cy-4,left-from,9);
       fill(g,SHADOW,right,cy-4,high-right,9);
       handle(g,LEFT,left-6,cy);
       handle(g,RIGHT,right,cy);
     }
   }
 } else {
   keycap(g,x+1,y+1,w-2,h-2,active,hot,action==CLOSE);
   g.setColor(action==MUTE&&effects==null?GRAY:ink);
   if(action==MUTE){
     g.fillRect(cx-8,cy-3,5,6);
     g.fillPolygon(new int[]{cx-4,cx+1,cx+1},new int[]{cy,cy-7,cy+7},3);
     if(volume==0||effects==null) g.drawLine(cx-6,cy-7,cx+7,cy+7);
     else {
       g.drawArc(cx,cy-4,9,8,-58,116); g.drawArc(cx-3,cy-7,16,14,-54,108);
     }
   } else if(action==PLAY){
     if(playing){
       g.fillRect(cx-5,cy-6,4,12); g.fillRect(cx+2,cy-6,4,12);
     } else g.fillPolygon(new int[]{cx-4,cx-4,cx+7},new int[]{cy-7,cy+7,cy},3);
   } else if(action==CLOSE){
     for(int i=-6;i<=6;i++){
       g.fillRect(cx+i-1,cy+i,3,1); g.fillRect(cx-i-1,cy+i,3,1);
     }
   } else if(width(g,label)<=w-3) centered(g,label,cx,cy+5,ink);
 }
 return next;
}

private int progress(int span,int ms){ return (int)((long)span*ms/duration);}

private void handle(Graphics2D g,Action action,int x,int cy){
 var r=new Rectangle(x-2,cy-12,10,24);
 buttons.put(action,r);
 fill(g,BLACK,x-1,cy-11,8,22);
 fill(g,drag==action || mouse!=null && r.contains(mouse)?WHITE:GOLD,x,cy-10,6,20);
 fill(g,SHADOW,x+2,cy-4,2,8);
}

private static String stamp(int ms){
 return ms/60000+":"+(ms/1000%60<10?"0":"")+ms/1000%60+"."+ms/100%10;
}

private void bars(Graphics2D g){
 buttons.clear();
 g.setFont(COMPACT);
 noTextAA(g);
 int w=box.width,right=box.x+w,size=bound(w/7,1,30);
 inset(g,box.x,box.y,w,TOP,STONE,LIP,SHADOW);
 button(g,CLOSE,right-size,size);
 inset(g,box.x,body.y+body.height,w,BAR,STONE,LIP,SHADOW);
 if(trimEnd>0){
   int from=button(g,EDIT,box.x,w<210?38:52,w<210?"Back":"Cancel",false);
   int save=w<310?44:144,to=right-size-save;
   button(g,SAVE,to,save,save==44?"Save":"Save as new replay",true);
   String range=stamp(trimStart)+" - "+stamp(trimEnd);
   if(width(g,range)>to-from) range=stamp(drag==RIGHT?trimEnd:trimStart);
   if(width(g,range)<=to-from) centered(g,range,(from+to)/2,box.y+19,LIGHT);
   button(g,SEEK,box.x,w);
   return;
 }
 var extra=primary.clip.extended;
 boolean toggle=extra!=null&&!extra.edited,edit=extra!=null&&extra.full&&extra.entry.delivery!=RecentDeaths.Delivery.IMPORTED&&duration>=1000;
 boolean free=focus.hud!=null,pair=alternate!=null,locked=locked();
 int room=w-size;
 if(edit) button(g,EDIT,box.x+(room-=38),38,"Edit",false);
 if(toggle){
   int width=w<310?47:98;
   String label=extra.full?"Death":"Full";
   button(g,TOGGLE,box.x+(room-=width),width,width==47?label:label+" Replay",false);
 }
 boolean compact=room<(pair?384:free?268:INFO_WIDTH);
 int info=toggle&&room<118?24:compact?60:INFO_WIDTH;
 int x=button(g,INFO,box.x,info,info==24?"":compact?"HC":"HC Kill Cam",false);
 if(free&&!pair&&room-info<72) pair=true;
 int tab=min(88,(box.x+room-x)/(alternate!=null?4:pair?1:2));
 if(alternate!=null){
   x=button(g,PK,x,tab,tab<54?"PK":"PK Cam",second==null&&focus.pk);
   x=button(g,DEATH,x,tab,tab<42?"D":tab<72?"Death":"Death Cam",second==null&&!focus.pk);
   if(primary.hud!=null&&alternate.hud!=null)
     x=button(g,SPLIT,x,tab,tab<34?"S":tab<86?"Split":"Split Screen",second!=null);
 }
 if(free &&(!pair || !locked)) x=button(g,REAL,x,tab,tab<64?"Real":"Real View",locked);
 if(free &&(!pair || locked)) button(g,FREE,x,tab,tab<70?"3D":"3D Replay",!locked);
 int grip=min(20,w/9),slider=effects==null?0:min(88,w/5);
 x=button(g,PLAY,box.x,size);
 x=button(g,SEEK,x,w-grip-slider-2*size);
 x=button(g,MUTE,x,size);
 x=button(g,VOLUME,x,slider);
 button(g,RESIZE,x,grip);
}

private void dismiss(){
 menu=List.of();
 menuInk.clear(); first=0;
 popup.setSize(0,0);
}

private void drawMenu(Graphics2D g,Dimension canvas){
 if(menu.isEmpty()) return;
 g.setFont(COMPACT);
 int w=popup.width;
 if(w==0){
   w=144;
   for(String line:menu) w=max(w,width(g,line)+12);
 }
 int n=min(menu.size(),max(1,(canvas.height-25)/16));
 first=min(first,menu.size()-n);
 Camera.place(popup,menuOrigin,canvas,w,n*16+23);
 String title=menu==GUIDE?"Replay controls":"Choose Option";
 if(n<menu.size()) title+="   "+(first+1)+"/"+menu.size();
 menuFrame(g,popup.x,popup.y,w,popup.height,title);
 for(int i=0;i<n;i++){
   int y=popup.y+i*16+33;
   boolean hover=mouse!=null&&popup.contains(mouse)&&mouse.y>=y-13&&mouse.y<y+3;
   String line=menu.get(first+i);
   Color ink=menuInk.get(first+i),action=hover?YELLOW:WHITE;
   int x=popup.x+5;
   if(ink==null) text(g,line,x,y,action);
   else {
     int split=line.indexOf(' ')+1;
     text(g,line.substring(split),text(g,line.substring(0,split),x,y,action),y,ink);
   }
 }
}

private Action drag;
private int held,clicks,blocked,previousVolume,lastX,lastY,trimAnchor;
private Point anchor,previousLocation;
private Rectangle origin;
private double previousArea;

synchronized boolean pointerOverReplay(){
 return primary!=null && mouse!=null &&(box.contains(mouse) || popup.contains(mouse));
}

private boolean locked(){ return focus.hud!=null &&(second!=null ||(focus.front.flags&2)==0);}

private Action hit(int button,boolean alt){
 boolean left=button==BUTTON1,right=button==BUTTON3;
 if((left || right) && camera!=null && camera.contains(mouse)) return NOTICE;
 if(!pointerOverReplay()) return null;
 if(popup.contains(mouse)) return BLOCK;
 if(alt &&(left || right)) return left?MOVE:RESET;
 if(right&&mouse.y<body.y) return HELP;
 for(var entry:buttons.entrySet()) if(entry.getValue().contains(mouse)){
   var key=entry.getKey();
   return left &&(effects!=null || !sound(key))?key:BLOCK;
 }
 if(focus.card.contains(mouse)&&!right) return !left?BLOCK:focus.card.loot.contains(mouse)?LOOT:TAB;
 if(!body.contains(mouse)) return left?MOVE:BLOCK;
 return right?INSPECT:locked()&&!left?BLOCK:CAMERA;
}

private void cancel(){
 if(drag==NOTICE&&camera!=null) camera.cancel();
 if(drag==VOLUME) volume=previousVolume;
 if(drag==MOVE||drag==RESIZE){
   area=previousArea; location=previousLocation;
 }
 drag=null;
}

private void saveSound(int level){
 volume=bound(level,0,100);
 if(volume>0) audible=volume;
 if(saveVolume!=null) saveVolume.accept(volume);
}

private boolean scrubbing(){ return drag==SEEK||drag==LEFT||drag==RIGHT;}

private void trim(Action edge,int at){
 if(edge==LEFT) trimStart=bound(at,0,trimEnd-1000);
 else trimEnd=bound(at,trimStart+1000,duration);
 seek(start+(edge==LEFT?trimStart:trimEnd-1));
}

private void seek(int position){
 if(playing||position!=time) command('t',position,0);
 playing=false; time=position;
}

private void slide(){
 if(drag!=VOLUME&&!scrubbing()) return;
 var slider=buttons.get(drag==VOLUME?VOLUME:SEEK);
 if(slider==null) return;
 double span=max(1,slider.width-2*PAD),fraction=max(0.,min(1.,(mouse.x-slider.x-PAD)/span));
 if(drag==VOLUME) volume=(int)round(fraction*100);
 else if(drag==SEEK) seek(bound((int)round(fraction*duration)+focus.clip.playbackOffset,start,end));
 else trim(drag,trimAnchor+(int)round((mouse.x-anchor.x)*(duration/span)));
}

@Override public synchronized MouseEvent mousePressed(MouseEvent e){
 mouse=e.getPoint();
 int button=e.getButton();
 if(button==NOBUTTON) return e;
 int mask=getMaskForButton(button);
 clicks&=~mask;
 blocked&=~mask;
 if(held!=0&&held!=mask){
   if(pointerOverReplay()){
     blocked|=mask;
     e.consume();
   }
   return e;
 }
 cancel();
 drag=hit(button,e.isAltDown());
 if(drag!=HELP) dismiss();
 held=drag==null?0:mask;
 if(drag==null) return e;
 e.consume();
 anchor=mouse; dragged=false;
 trimAnchor=drag==LEFT?trimStart:trimEnd;
 lastX=lastY=0;
 previousLocation=location; previousArea=area;
 previousVolume=volume;
 origin=new Rectangle(box);
 if(drag==NOTICE) camera.press(mouse,e.isAltDown());
 if(drag==INSPECT){
   Track view=second!=null&&second.panel.contains(mouse)?second:focus;
   menu=view.inspect(mouse);
   menuOrigin=mouse;
 }
 slide();
 return e;
}

@Override public synchronized MouseEvent mouseDragged(MouseEvent e){
 mouse=e.getPoint();
 if(held==0){
   if((blocked&e.getModifiersEx())!=0) e.consume();
   return e;
 }
 e.consume();
 dragged=true;
 int dx=mouse.x-anchor.x,dy=mouse.y-anchor.y;
 if(drag==NOTICE&&held==BUTTON1_DOWN_MASK) camera.drag(mouse,size.get());
 else if(drag==RESIZE||drag==MOVE){
   var canvas=size.get();
   if(drag==RESIZE){
     double ratio=aspect(),width=max(168,origin.width+(abs(dx)>=abs(dy*ratio)?dx:dy*ratio));
     area=min(100,100*width*(TRIM+width/ratio)/max(1,canvas.width)/max(1,canvas.height));
     location=origin.getLocation();
   } else location=Camera.clamp(new Point(origin.x+dx,origin.y+dy),canvas,origin.width,origin.height);
 } else if(drag==CAMERA&&!locked()){
   int x=(int)round(dx*(double)WIDTH/max(1,origin.width));
   int y=(int)round(dy*(double)HEIGHT/max(1,origin.height-TRIM));
   if(x!=lastX||y!=lastY) command(e.isShiftDown()?'m':'o',x-lastX,y-lastY);
   lastX=x; lastY=y;
 } else slide();
 return e;
}

@Override public synchronized MouseEvent mouseReleased(MouseEvent e){
 mouse=e.getPoint();
 int button=e.getButton();
 if(button==NOBUTTON) return e;
 int mask=getMaskForButton(button);
 if((blocked&mask)==0&&held!=mask) return e;
 e.consume();
 clicks|=mask;
 blocked&=~mask;
 if(held!=mask) return e;
 held=0;
 slide();
 Action action=drag;
 drag=null;
 if(action==NOTICE) camera.release(mouse,button==BUTTON3);
 else if(focus!=null&&action!=null){
   if(action==VOLUME){
     if(volume!=previousVolume) saveSound(volume);
   } else if(action==RESIZE||action==MOVE){
     if(action==RESIZE&&area!=previousArea) saveArea.accept(max(1,(int)round(area)));
     if(location!=previousLocation) saveLocation.accept(location);
   } else if(action==RESET) saveLocation.accept(location=null);
   else if(action==hit(button,e.isAltDown())){
     if(action.view!=0) command('v',action.view,focus.front.time);
     else if(action==PLAY || action==CAMERA && button==BUTTON1 && !dragged) command('p',0,0);
     else if(action==TOGGLE) command('F',0,0);
     else if(action==EDIT||action==SAVE){
       if(trimEnd>0){
         if(action==SAVE) command('E',trimStart,trimEnd);
         trimEnd=0;
       } else {
         trimStart=0; trimEnd=duration;
         seek(time);
       }
     }
     else if(action==MUTE) saveSound(volume==0?audible:0);
     else if(action==TAB) focus.card.click(mouse);
     else if(action==LOOT){
       hideLoot=!hideLoot;
       if(saveLoot!=null) saveLoot.accept(hideLoot);
     }
     else if(action==INFO) focus.card.open=!focus.card.open;
     else if(action==HELP){
       boolean show=menu!=GUIDE;
       dismiss();
       if(show){
         menu=GUIDE;
         menuOrigin=new Point(box.x,body.y);
       }
     } else if(action==CLOSE){
       command('x',0,0);
       end();
     }
   }
 }
 return e;
}

@Override public synchronized MouseEvent mouseClicked(MouseEvent e){
 int button=e.getButton(),mask=button==NOBUTTON?0:getMaskForButton(button);
 if((clicks&mask)!=0){
   clicks&=~mask;
   e.consume();
   mouse=e.getPoint();
   if(button==BUTTON2&&e.getClickCount()==2&&hit(button,false)==CAMERA) command('r',0,0);
 }
 return e;
}

@Override public synchronized MouseWheelEvent mouseWheelMoved(MouseWheelEvent e){
 mouse=e.getPoint();
 Action target=hit(BUTTON1,false);
 if(target==null) return e;
 e.consume();
 int steps=e.getWheelRotation();
 if(!menu.isEmpty()) first=bound(first+steps,0,menu.size()-1);
 else if(drag==null && (target==LEFT || target==RIGHT))
   trim(target,(target==LEFT?trimStart:trimEnd)-steps*100);
 else if(drag==null&&sound(target)) saveSound(volume-5*steps);
 else if(target==CAMERA&&!locked()&&drag!=VOLUME) command('z',steps,0);
 return e;
}

@Override public synchronized MouseEvent mouseMoved(MouseEvent e){
 mouse=e.getPoint();
 if(menu!=GUIDE&&!popup.isEmpty()&&!popup.intersects(mouse.x-10,mouse.y-10,21,21)) dismiss();
 return e;
}

@Override public MouseEvent mouseEntered(MouseEvent e){ return mouseMoved(e);}
@Override public synchronized MouseEvent mouseExited(MouseEvent e){
 mouse=null;
 if(menu!=GUIDE) dismiss();
 return e;
}

@Override public synchronized void keyPressed(KeyEvent e){
 if(camera!=null&&e.getKeyCode()==KeyEvent.VK_ALT&&!e.isAltGraphDown()) camera.alt=true;
}

@Override public synchronized void keyReleased(KeyEvent e){
 if(camera!=null&&e.getKeyCode()==KeyEvent.VK_ALT) camera.alt=false;
}

@Override public void keyTyped(KeyEvent e){}

@Override public synchronized void focusLost(){
 cancel();
 dismiss();
 blocked|=held;
 held=0; mouse=null;
 if(camera!=null) camera.cancel();
}
}
