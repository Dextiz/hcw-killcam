package se.sandr.killcam;

import se.sandr.killcam.Crowd.*;
import static java.lang.Math.*;
import static se.sandr.killcam.HudPaint.*;
import static se.sandr.killcam.Trajectories.*;
import static se.sandr.killcam.Rasterizer.*;
import static se.sandr.killcam.SceneArt.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.*;
import se.sandr.killcam.KillCamRuntime.*;
import net.runelite.api.gameval.SpriteID;
import se.sandr.killcam.Playback.Camera;
import static se.sandr.killcam.Ground.*;
import static se.sandr.killcam.Timeline.*;

final class ReplayScene{
@lombok.RequiredArgsConstructor
static final class Span{
 final int start;
 final Pose pose;
 int last;
 Pose next;
}

static long opponent(NpcData npc){ return ((long)npc.index<<32)+npc.actorKey;}

static final class World{
 private final Map<Object,ReplayClip.Track<Span>>motion=new HashMap<>();
 private int spans;

 void observe(Object key,Pose pose,int previous,int time){
   if(pose.seq<0||spans>=16384) return;
   var track=motion.computeIfAbsent(key,k->new ReplayClip.Track<>(v->v.start));
   var span=track.last();
   if(span!=null&&span.last==previous){
     span.last=time;
     var a=span.pose;
     if(a.equals(pose)) return;
     if(a.id==pose.id&&a.seq==pose.seq&&a.move==pose.move)
       span.next=pose;
   }
   var sample=new Span(time,pose);
   sample.last=time;
   track.add(sample);
   spans++;
   bytes+=track.size()==1?256:96;
 }

 Span transition(Object key,Pose pose,int time,java.util.function.IntPredicate filter){
   var track=motion.get(key);
   var s=track==null?null:track.atOrBefore(time);
   return s!=null&&s.next!=null&&s.pose.equals(pose)&&filter.test(pose.seq)
       &&(pose.move<0 || filter.test(pose.move))?s:null;
 }

 final Ground[] ground;
 final Map<Pose,Mesh>models=new HashMap<>();
 final Map<Integer,Pattern>textures=new HashMap<>();
 final BitSet contoured=new BitSet();
 final Map<Integer,BufferedImage>icons=new HashMap<>();
 final Map<Integer,String>names=new HashMap<>(),items=new HashMap<>();
 final Map<Integer,Integer>levels=new HashMap<>();
 final Map<Integer,int[]>phases=new HashMap<>();
 final Map<Integer,AssetJob.Hit>hits=new LinkedHashMap<>();
 long bytes;

 World(ReplayClip clip){
   ground=new Ground[clip.transitions.size()+1];
   Arrays.setAll(ground,i->new Ground(clip,i));
   bytes=ground.length*524288L+(clip.hasRealView()?MAP_SIZE*MAP_SIZE*4L:0);
 }

 Mesh get(Pose key){
   Mesh mesh=models.get(key);
   return mesh!=null?mesh:models.get(key.base());
 }
}

final ReplayClip clip;
World world;
private Rasterizer r;
private Ground land,mapped;
private final byte[] floorTrim=new byte[GRID*GRID];
private final BitSet replaced=new BitSet();
private BufferedImage minimap;
private int time,scene;
private final Map<Integer,Vertex>hits=new HashMap<>();
private final Set<Integer>measured=new HashSet<>();
private final ArrayList<ReplayClip.Frame>shots=new ArrayList<>();
private final Paths paths=new Paths();
private float scale;
private final Map<Long,BufferedImage>stamps=new HashMap<>();
private final Map<ActorData,Tile>tiles=new IdentityHashMap<>();

static final class Tile{
 final ActorData actor;
 final int model,first;
 int last;
 Tile before,after;

 Tile(ActorData a,int id,int time,Tile p){
   actor=a; model=id;
   first=last=time;
   if(p!=null&&p.model==id&&a.near(p.actor,1)){
     before=p; p.after=this;
   }
 }

 int center(){
   if(before==null) return actor.motion==null?first-320:first;
   return after==null?last+320:(first+last)/2;
 }

 float progress(int time){
   if(after.actor.motion!=null)
     return 1-clamp((after.first-time)/(float)min(320,after.first-center()),0,1);
   float cross=(last+after.first)*.5f,half=time<cross?cross-center():after.center()-cross;
   return .5f+.5f*clamp((time-cross)/min(320,half),-1,1);
 }
}

ReplayScene(ReplayClip clip){
 this.clip=clip;
 clip.restoreEquipment();
 for(var f: clip.frames) if(f.state.shot!=null) shots.add(f);
 // A change of tile marks the crossing between two centers.
 var tails=new HashMap<Integer,Tile>();
 int previous=-1;
 for(var f: clip.crowd.frames){
   if(f.time-previous>700||clip.sceneAt(previous)!=clip.sceneAt(f.time)) previous=-1;
   var prior=previous<0?null:clip.stateAt(f.time-1).npc;
   var npc=clip.stateAt(f.time).npc;
   var focus=npc==null?null:tails.remove(npc.actorKey);
   if(focus!=null&&focus.last==previous) new Tile(npc.actor,npc.id,f.time,focus);
   for(var m: f.members){
     var a=m.actor;
     if(m.model<0||a.motion!=null) continue;
     var p=tails.get(m.key);
     if(p!=null&&p.last!=previous) p=null;
     if(p==null||p.model!=m.model||!a.near(p.actor,0)){
       boolean same=prior!=null&&prior.actorKey==m.key&&prior.id==m.model&&a.near(prior.actor,0);
       p=new Tile(same?prior.actor:a,m.model,f.time,p);
       tails.put(m.key,p);
     }
     p.last=f.time;
     tiles.put(a,p);
   }
   previous=f.time;
 }
}

boolean hasPlayerModel(){
 if(world==null) return false;
 for(var f: clip.frames)
   if(f.state.visible&&world.get(actor(~f.look,f.state.actor))!=null) return true;
 return false;
}

Camera camera(int time){
 Camera saved=Projection.manual(clip,time);
 if(saved!=null) return saved;
 int[] a=!clip.rich&&!clip.test?clip.stateAt(time).camera:null;
 if(a==null||a.length<3) a=ReplayClip.standardCamera();
 return new Camera(a[0],a[1],a[2]);
}

static float x(ActorData a){ return a.x+(a.motion==null?.5f:a.motion.x/128f);}
static float y(ActorData a){ return a.y+(a.motion==null?.5f:a.motion.y/128f);}

private float part(int start,int end){
 return end>start&&end-start<=700&&clip.sceneAt(end)==scene
    ?clamp((time-start)/(float)(end-start),0,1):0;
}

BufferedImage still(){
 int t=clip.previewTime();
 var clock=new Playback(clip,0,KillCamConfig.ReplayStyle.REPLAY_3D_FIRST);
 var camera=clock.camera=new Camera(camera(t).yaw,212,980);
 var frame=clip.crowd.frames.atOrBefore(t);
 int key=clip.publicTrack||clip.remote?0:clip.names.uniqueSlot(clip.pkVictim==null?clip.killer:clip.pkVictim);
 var other=frame!=null&&clip.sceneAt(frame.time)==clip.sceneAt(t)?frame.player(key):null;
 if(other!=null && (clip.pkVictim!=null || clip.killer!=null || clip.sharedNames.get(0)!=null)){
   var a=clip.stateAt(t).actor;
   float x=x(other.actor)-x(a),y=y(other.actor)-y(a);
   camera.x=x/2; camera.y=y/2;
   camera.yaw=(float)atan2(y,x)/ANGLE;
   camera.distance=(float)max(980,400+225*hypot(x,y));
 }
 var image=new BufferedImage(354,204,BufferedImage.TYPE_INT_RGB);
 var raster=new Rasterizer(image);
 renderPixels(raster,1,t,clock,null);
 return net.runelite.client.util.ImageUtil.resizeImage(image,Library.WIDTH,Library.HEIGHT);
}

void renderPixels(Rasterizer raster,int id,int t,Playback clock,Pair.Partner partner){
 r=raster;
 r.time=time=t;
 scene=clip.sceneAt(time);
 land=world.ground[scene];
 int i=clip.frameAt(time);
 var f=clip.frames.get(i);
 var next=clip.frames.get(min(clip.frames.size()-1,i+1));
 var state=f.state;
 var a=state.actor;
 var b=next.state.actor;
 float u=a.near(b,2)&&next.state.visible?part(f.time,next.time):0;
 float x=mix(x(a),x(b),u),y=mix(y(a),y(b),u);
 var h=clip.healthAt(time);
 boolean pov=clock.camera==null&&clip.hasRealView()
    &&Projection.apply(clip,r,time,x,y,land.height(x,y));
 int[] map=pov?clip.pov.at(MINIMAP,t):NONE;
 boolean visibleMap=pov &&(map.length==2?map[1]>0:clip.pov.total(MINIMAP)==0);
 if(visibleMap&&mapped!=land){
   minimap=land.minimap();
   mapped=land;
 }
 r.minimap=visibleMap?minimap:null;
 if(!pov){
   var camera=clock.camera==null?camera(time):clock.camera;
   float cx=x+camera.x,cy=y+camera.y;
   r.size(WIDTH,HEIGHT,WIDTH,false);
   r.reset(cx,cy,land.height(cx,cy)+95,camera.yaw,camera.pitch,camera.distance);
 }
 try{
   Arrays.fill(r.rgb,0,r.width*r.height,0x242b2a);
   r.targets.width=pov?clip.pov.at(CAM,time)[8]:WIDTH;
   scale=(float)r.width/r.targets.width;
   scenery(x,y,turn(a.yaw,b.yaw,u));
   if(state.visible){
     hits.clear();
     var icons=clip.overheadAt(time);
     figure(-1,~f.look,clip.name,0,a,b,u,h.hp,h.max,icons==null?null:icons.player,this);
     var npc=state.npc;
     if(npc!=null){
       var n=next.state.npc;
       figure(-2,npc.id,null,0,npc.actor,n!=null&&n.id==npc.id&&opponent(n)==opponent(npc)?n.actor:null,
           part(f.time,next.time),npc.hp,npc.scale,icons==null?null:icons.npc,this);
       if(npc.actorKey>=0) hits.put(npc.actorKey,hits.get(-2));
     }
     flights(crowd(partner,npc));
     r.finish();
     splats(i);
   } else r.finish();
   r.id=id;
   r.flags=(clock.playing?1:0)|(clock.camera==null?0:2)|(pov?4:0);
   r.hp=(short)h.hp; r.maximum=(short)h.max;
 } finally{
   r=null;
 }
}

private void animated(Object key,Pose pose,Mesh mesh,Mesh next,float t,
   float x,float y,float z,float yaw,int pick){
 if(key!=null&&r.smoothing!=null){
   var span=world.transition(key,pose,time,r.smoothing);
   next=null;
   if(span!=null&&world.models.get(pose)==mesh&&clip.sceneAt(span.start)==scene){
     t=part(span.start,span.last);
     if(t>0) next=world.models.get(span.next);
   }
 }
 r.draw(mesh,next,t,x,y,z,yaw,pick,null);
}

private void draw(Object key,Pose pose,float x,float y,float z,float yaw){
 animated(key,pose,world.get(pose),null,0,x,y,z,yaw,0);
}

private void scenery(float playerX,float playerY,float yaw){
 r.targets.items=world.items;
 land.draw(r,false);
 var frames=clip.arena.frames;
 int index=frames.at(time);
 var current=index<0?null:frames.get(index);
 var snap=current!=null&&clip.sceneAt(current.time)==scene?current.snapshot:Arena.Snapshot.EMPTY;
 replaced.clear();
 for(var p: snap.props){
   replaced.set(p.key.id&0xffff);
   if(p.model>=0) draw(p.key,prop(p),p.x,p.y,p.height,p.yaw);
 }
 Arrays.fill(floorTrim,(byte)0);
 scenery: for(var p: land.props){
   if(replaced.get(p.id&0xffff)) for(var a: snap.props)
     if(a.key.id==p.id&&abs(a.key.x-p.x)<=1&&abs(a.key.y-p.y)<=1) continue scenery;
   if(!p.resolved){
     p.mesh=world.models.get(plain(p.type,p.id)); p.resolved=true;
   }
   var mesh=p.mesh;
   if(mesh==null) continue;
   if(p.type==22&&mesh.height<=64){
     int cell=land.cell(p.x,p.y);
     if(p.layer==land.floor(cell)) floorTrim[cell]=(byte)mesh.height;
   }
   r.draw(mesh,null,0,p.x*128,p.y*128,p.z,p.yaw,0,
       world.contoured.get(p.id)?p.layer:null);
 }
 for(var f: snap.floor)
   draw(null,plain(f.type,f.id),f.x*128+64,f.y*128+64,land.height(f.x+.5f,f.y+.5f)+2,f.yaw);
 for(var n: snap.storms)
   draw(-3-n.index,storm(n),n.x,n.y,land.height(n.x/128f,n.y/128f),n.yaw);
 var next=current!=null&&index+1<frames.size()?frames.get(index+1):null;
 int start=current==null?0:current.time;
 var actor=snap.impacts.isEmpty()?null:clip.stateAt(start).actor;
 float t=next==null||next.time-start>240?0:part(start,next.time);
 for(var p: snap.impacts){
   Mesh to=null;
   if(t>0) for(var q: next.snapshot.impacts)
     if(p.id==q.id&&p.x==q.x&&p.y==q.y&&p.height==q.height&&q.frame>p.frame){
       to=world.models.get(effect(q.id,q.frame));
       break;
     }
   var mesh=world.get(effect(p.id,p.frame));
   if(mesh==null) continue;
   if(p.height>16&&p.x==x(actor)*128&&p.y==y(actor)*128){
     if(!released(this,actor,mesh))
       r.draw(mesh,to,t,playerX*128,playerY*128,land.height(playerX,playerY)+p.height,yaw,0,null);
     continue;
   }
   float x=p.x/128f,y=p.y/128f;
   int cell=land.cell(x,y);
   var floor=land.floor(cell);
   boolean follow=mesh.groundEffect&&abs(p.height)<=16;
   float z=floor.height(x,y)+(follow?floorTrim[cell]+2:p.height);
   r.draw(mesh,to,t,p.x,p.y,z,0,0,follow?floor:null);
 }
 var base=clip.location(scene);
 for(var d: clip.loot.drops) if(d.visible(time)){
   float x=base.x-RADIUS+d.tile/SIDE+.5f,y=base.y-RADIUS+d.tile%SIDE+.5f,z=land.height(x,y);
   r.draw(world.get(item(d)),null,0,x*128,y*128,z+2,0,~d.tile,null);
   if(r.targets.labels.size()>=128||hypot(x-playerX,y-playerY)*128>2500) continue;
   var p=r.project(new Vertex(),x*128,y*128,z+20);
   if(p.d>=48&&p.x>=0&&p.x<r.width&&p.y>=0&&p.y<r.height)
     r.targets.ground(d,p.x/scale,p.y/scale);
 }
}

private Pair.Partner crowd(Pair.Partner pair,NpcData npc){
 var frames=clip.crowd.frames;
 int i=frames.at(time);
 if(i<0) return null;
 var f=frames.get(i);
 if(clip.sceneAt(f.time)!=scene) return null;
 var next=frames.get(min(i+1,frames.size()-1));
 float t=part(f.time,next.time);
 var paired=pair==null?null:pair.member(clip,i,time);
 var names=clip.publicTrack||clip.remote?clip.sharedNames:clip.names;
 for(int j=0;j<f.members.length;j++){
   var m=f.members[j];
   if(npc!=null && m.model==npc.id &&(m.key==npc.actorKey || npc.actorKey<0
      &&m.actor.near(npc.actor,0))) continue;
   ActorData b=null;
   var same=j<next.members.length?next.members[j]:null;
   if(same!=null&&same.key==m.key&&same.model==m.model) b=same.actor;
   else for(var n: next.members) if(n.key==m.key&&n.model==m.model){ b=n.actor; break;}
   int hp=m.actor.barAt(time-f.time),max=Precision.BAR_WIDTH;
   int[][] icons=null;
   ReplayScene source=this;
   if(m==paired){
     source=pair.source;
     int at=pair.peerTime(clip,time);
     var overhead=source.clip.overheadAt(at);
     if(overhead!=null) icons=overhead.player;
     if(hp<0){
       var h=source.clip.healthAt(at);
       hp=h.hp; max=h.max;
     }
   }
   figure(m.key,m.model,names.get(m.key),names.combat(m.key),m.actor,b,t,hp,max,icons,source);
 }
 return paired==null?null:pair;
}

private static final int[] BARS={2176,2431,2178,2180,2971,2182,5609,2184,0,2186,0,2188,0,2190};

static int barId(int scale){
 int i=scale/10-3;
 return scale%10==0&&i>=0&&i<BARS.length&&BARS[i]!=0?BARS[i]:BARS[0];
}

private boolean released(ReplayScene source,ActorData a,Mesh held){
 if(held!=null) for(var s: source.clip.crowd.shots){
   int age=time-clip.playbackOffset+source.clip.playbackOffset-s.time-s.delay;
   if(age<0||age>150||s.fromX!=a.x||s.fromY!=a.y) continue;
   var shot=source.world.get(effect(s.effect,0));
   if(shot!=null&&shot.model==held.model) return true;
 }
 return false;
}

private void figure(int key,int id,String label,int level,ActorData a,ActorData b,float t,
   int hp,int max,int[][] icons,ReplayScene source){
 if(!a.near(b,2)){ b=a; t=0;}
 Pose pose=actor(id,a);
 Mesh mesh=world.get(pose);
 if(mesh==null) return;
 float x=mix(x(a),x(b),t),y=mix(y(a),y(b),t);
 var tile=tiles.get(a);
 if(tile!=null){
   var from=time>=tile.center()?tile:tile.before;
   if(from!=null&&from.after!=null){
     float u=from.progress(time);
     x=mix(x(from.actor),x(from.after.actor),u);
     y=mix(y(from.actor),y(from.after.actor),u);
   } else if(tile.actor.motion!=null){
     x=x(tile.actor);
     y=y(tile.actor);
   }
 }
 float z=land.height(x,y),yaw=turn(a.yaw,b.yaw,t);
 if(id>=0){
   label=world.names.get(id);
   level=world.levels.getOrDefault(id,0);
 }
 int pick=r.targets.actor(id,label,x,y,level);
 float px=x*128,py=y*128;
 Object track=key==-2 ?(Object) opponent(clip.stateAt(time).npc):key;
 animated(track,pose,mesh,t>0&&r.smoothing==null?world.get(actor(id,b)):null,t,px,py,z,yaw,pick);
 if(a.spots!=null) for(var s: a.spots){
   Mesh to=null;
   if(t>0&&b.spots!=null) for(var q: b.spots)
     if(q.id==s.id&&q.height==s.height&&q.frame>s.frame){
       to=world.models.get(effect(q.id,q.frame));
       break;
     }
   var spot=world.get(effect(s.id,s.frame));
   if(!released(source,a,spot)) r.draw(spot,to,t,px,py,z+s.height,yaw,0,null);
 }
 int h=max(50,mesh.height);
 var middle=r.project(new Vertex(),px,py,z+(id<0?145:min(145,h*.65f)));
 middle.bar=-10000;
 if(middle.d<48) return;
 hits.put(key,middle);
 if(max>0 && hp>=0 || icons!=null && icons.length!=0){
   var top=r.project(new Vertex(),px,py,z+h+16);
   float cx=top.x/scale,cy=top.y/scale;
   middle.bar=round(cy);
   var art=source.world.icons;
   r.targets.labels.add((g,d)->overhead(g,round(cx*d),round(cy*d),hp,max,
       key==-2?barId(max):BARS[0],icons,art));
 }
}

private static void overhead(Graphics2D g,int x,int y,int hp,int max,int bar,int[][] icons,
   Map<Integer,BufferedImage>art){
 if(max>0&&hp>=0){
   var front=art.get(bar<<8);
   var back=art.get((bar+1)<<8);
   int width=front==null?30:front.getWidth();
   int left=x-width/2,fill=min(width,max(hp>0?1:0,hp*width/max));
   if(front!=null&&back!=null){
     g.drawImage(back,left,y-5,null);
     g.drawImage(front,left,y-5,left+fill,y,0,0,fill,5,null);
   } else {
     fill(g,Color.RED,left,y-5,width,5);
     fill(g,Color.GREEN,left,y-5,fill,5);
   }
   y-=8;
 }
 if(icons!=null) for(int[] icon: icons){
   var image=art.get(icon[0]<<8|icon[1]);
   if(image!=null){
     y-=image.getHeight()+1;
     g.drawImage(image,x-image.getWidth()/2,y,null);
   }
 }
}

private static final AssetJob.Hit DEFAULT=new AssetJob.Hit();

private BufferedImage stamp(int id,int value,AssetJob.Hit style){
 long key=key(id,value);
 var stamp=stamps.get(key);
 if(stamp!=null) return stamp;
 var sprite=style==DEFAULT?null:world.icons.get(style.icon);
 stamp=raster(null,40,32,BufferedImage.TYPE_INT_ARGB,g->{
   if(sprite!=null) center(g,sprite,20,16);
   else {
     g.setColor(value==0?Color.BLUE:Color.RED); g.fillOval(10,6,20,20);
   }
   if(!style.blank){
     g.setFont(style.font==SpriteID.B12_FULL?BOLD
        :style.font==SpriteID.P12_FULL?NORMAL:SMALL);
     noTextAA(g);
     centered(g,Integer.toString(value),20,20+style.baseline,Color.WHITE);
   }
 });
 if(stamps.size()>=96) stamps.clear();
 stamps.put(key,stamp);
 return stamp;
}

private void splats(int index){
 var current=clip.frames.get(index).state.npc;
 for(int i=index;i>=0;i--){
   var frame=clip.frames.get(i);
   int age=time-frame.time;
   if(age>=3000||clip.sceneAt(frame.time)!=scene) break;
   var s=frame.state;
   if(s.hit==null||age<0) continue;
   int target=s.hitTarget,id=ReplayClip.hitsplatId(s.hit);
   if(ReplayClip.hitsNpc(s.hit)) target=s.npc==null||s.npc.actorKey<0?-2:s.npc.actorKey;
   var p=hits.get(target);
   if(p==null || p.splats>=4 || target==-2 &&(s.npc==null || current==null || s.npc.id!=current.id))
     continue;
   var style=world.hits.getOrDefault(id,DEFAULT);
   if(age>=style.life) continue;
   int slot=p.splats++;
   float x=p.x/scale,y=p.y/scale;
   var image=stamp(id,s.hit[1],style);
   r.targets.labels.add((g,d)->center(g,image,round(x*d)+(slot==2?-21:slot==3?21:0),
       max(round(y*d),round(p.bar*d)+(p.splats>1?36:14))
       -(slot==1?22:slot>1?11:0)));
 }
}

private void projectile(World art,int id,int age,float x,float y,float z,float yaw){
 var frames=art.phases.get(id);
 int i=0;
 float u=0;
 Mesh next=null;
 if(frames!=null){
   int n=frames.length-1,t=age%frames[n];
   while(t>=frames[i+1]) i++;
   u=(float)(t-frames[i])/(frames[i+1]-frames[i]);
   next=art.models.get(effect(id,(i+1)%n));
 }
 r.draw(art.get(effect(id,i)),next,u,x,y,z,yaw,0,null);
}

private void samples(ReplayClip recording,int at,Map<Integer,Shot>selected){
 var tape=recording.pov;
 measured.clear();
 if(tape==null) return;
 var rows=tape.rows(PROJECTILE);
 for(int i=rows.at(at);i>=0;i--){
   var row=rows.get(i);
   if(at-row.t>75||scene!=recording.sceneAt(row.t)) break;
   int[] v=row.v;
   if(selected!=null){
     var shot=selected.get(v[KEY]);
     if(shot==null||shot.effect!=v[EFFECT]) continue;
   }
   if(!measured.add(v[KEY])) continue;
   int age=v[AGE]*CYCLE+at-row.t;
   if(age>=(v[LIFE]+1)*CYCLE) continue;
   float yaw=v[YAW];
   var a=recording.stateAt(row.t).actor;
   float x=x(a)*128+v[X],y=y(a)*128+v[Y],z=land.height(x(a),y(a))+v[Z];
   for(int j=i+1;j<rows.size()&&j<=i+MAX_ACTIVE*2;j++){
     var next=rows.get(j);
     if(next.t-row.t>100||recording.sceneAt(next.t)!=scene) break;
     int[] q=next.v;
     if(q[KEY]!=v[KEY]||q[EFFECT]!=v[EFFECT]||q[AGE]<=v[AGE]) continue;
     var b=recording.stateAt(next.t).actor;
     float u=part(row.t+time-at,next.t+time-at);
     x=mix(x,x(b)*128+q[X],u);
     y=mix(y,y(b)*128+q[Y],u);
     z=mix(z,land.height(x(b),y(b))+q[Z],u);
     yaw=turn(v[YAW],q[YAW],u);
     age=round(mix(v[AGE]*CYCLE,q[AGE]*CYCLE,u));
     break;
   }
   if(selected==null) paths.add(v[EFFECT],age,v[LIFE]*CYCLE,x,y);
   projectile(world,v[EFFECT],age,x,y,z,yaw);
 }
}

private void flights(Pair.Partner peer){
 paths.clear();
 samples(clip,time,null);
 if(peer!=null&&!peer.measured.isEmpty())
   samples(peer.source.clip,peer.peerTime(clip,time),peer.measured);
 for(var f: shots){
   var state=f.state;
   var s=state.shot;
   int age=time-f.time-s.delay;
   if(age<0||age>s.duration||clip.sceneAt(f.time)!=scene) continue;
   float x=x(state.actor),y=y(state.actor),u=s.outgoing?0:1;
   flight(this,s.id,age,s.duration,x+s.dx*u,y+s.dy*u,
       x+s.dx*(1-u),y+s.dy*(1-u),s.outgoing
          ?state.npc==null?Shot.TILE:state.npc.actorKey
          :Shot.LOCAL);
 }
 for(var s: clip.crowd.shots){
   int age=time-s.time-s.delay;
   if(age<0 || age>s.duration || scene!=clip.sceneAt(s.time) || peer!=null && peer.measured.containsValue(s)) continue;
   flight(this,s,age,s.target);
 }
 if(peer!=null) for(var s: peer.missing) flight(peer.source,s,peer.peerTime(clip,time)-s.time-s.delay,Shot.LOCAL);
}

private void flight(ReplayScene source,Shot s,int age,int key){
 flight(source,s.effect,age,s.duration,s.fromX+.5f,s.fromY+.5f,s.toX+.5f,s.toY+.5f,key);
}

private ActorData target(int key){
 var state=clip.stateAt(time);
 if(key==Shot.LOCAL) return state.actor;
 if(key<0) return null;
 if(state.npc!=null&&state.npc.actorKey==key) return state.npc.actor;
 var row=clip.crowd.frames.atOrBefore(time);
 if(row!=null&&clip.sceneAt(row.time)==scene)
   for(var m: row.members) if(m.key==key) return m.actor;
 return null;
}

private void flight(ReplayScene source,int id,int age,int duration,float a,float b,float x,float y,int key){
 if(age<0||age>duration||duration<=0) return;
 var recipient=target(key);
 if(recipient!=null){
   x=x(recipient);
   y=y(recipient);
 }
 float t=age/(float)duration,px=mix(a,x,t)*128,py=mix(b,y,t)*128;
 if(paths.match(id,age,duration,px,py)) return;
 float z=mix(land.height(a,b),land.height(x,y),t)+72+160*t*(1-t),angle=(float)atan2(a-x,b-y);
 var shot=source.world.get(effect(id,0));
 var frame=source.clip.arena.frames.atOrBefore(time-clip.playbackOffset+source.clip.playbackOffset-age);
 if(shot!=null&&frame!=null) for(var p: frame.snapshot.impacts){
   if(p.height<=16||p.x!=a*128||p.y!=b*128) continue;
   var held=source.world.get(effect(p.id,p.frame));
   if(held==null||held.model!=shot.model||held.xyz.length!=shot.xyz.length) continue;
   float shift=0;
   for(int j=2;j<held.xyz.length;j+=3) shift+=held.xyz[j]-shot.xyz[j];
   shift*=3*(1-t)/held.xyz.length;
   px+=shift*sin(angle);
   py+=shift*cos(angle);
   z+=(p.height+held.height-shot.height-72)*(1-t);
   break;
 }
 projectile(source.world,id,age,px,py,z,angle/ANGLE);
}
}
