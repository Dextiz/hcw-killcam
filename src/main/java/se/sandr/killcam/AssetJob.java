package se.sandr.killcam;

import java.util.*;
import net.runelite.api.Client;
import net.runelite.client.game.SpriteManager;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.ReplayScene.World;

final class AssetJob extends SceneArt{
 private final SpriteManager sprites;
 private final long started=System.nanoTime();
 private final Set<Pose>bases=new LinkedHashSet<>(),frames=new LinkedHashSet<>();
 private final Set<Integer>icons=new LinkedHashSet<>();
 private int map,round;
 private boolean staged;

 AssetJob(Client client,SpriteManager sprites,ReplayClip clip,long budget){
   super(client,clip,new World(clip),budget);
   this.sprites=sprites;
   bar(30);
   int prev=-1;
   for(var frame : clip.frames){
     var s=frame.state;
     int time=s.visible ? frame.time : -1;
     if(s.hit!=null && world.hits.size()<32)
       world.hits.computeIfAbsent(ReplayClip.hitsplatId(s.hit),id -> new Hit());
     if(s.npc!=null && s.npc.hp>=0) bar(s.npc.scale);
     addActor(-1,~frame.look,s.actor,prev,time);
     if(s.npc!=null)
       addActor(ReplayScene.opponent(s.npc),s.npc.id,s.npc.actor,prev,time);
     prev=frame.time;
     if(s.shot!=null) projectile(s.shot.id);
   }
   for(var row : clip.overheads){
     icons(row.icons.player);
     icons(row.icons.npc);
   }
   prev=-1;
   for(var row : clip.crowd.frames){
     for(var m : row.members) addActor(m.key,m.model,m.actor,prev,row.time);
     prev=row.time;
   }
   for(var s : clip.crowd.shots) projectile(s.effect);
   if(clip.pov!=null) for(var row : clip.pov.rows(PovTrack.PROJECTILE))
     projectile(row.v[PovProjectiles.EFFECT]);
   prev=-1;
   for(var row : clip.arena.frames){
     var v=row.snapshot;
     for(var p : v.props) if(p.model>=0) animate(p.key,prop(p),prev,row.time);
     for(var p : v.floor) add(plain(p.type,p.id));
     for(var p : v.tornadoes) animate(-3-p.index,storm(p),prev,row.time);
     prev=row.time;
     for(var p : v.impacts) add(effect(p.id,p.frame));
   }
   for(var d : clip.loot.drops) add(item(d.id));
 }

 private void projectile(int id){
   add(effect(id,0));
   if(world.phases.size()<64) world.phases.put(id,null);
 }

 private void bar(int scale){
   int id=ReplayScene.barId(scale);
   icons.add(id<<8);
   icons.add((id+1)<<8);
 }

 static final class Hit{
   int icon,life=1000,baseline,font;
   boolean blank;
 }

 private void hitIcon(int id,Hit hit){
   try{
     variants: for(int n=0; n<4 && id>=0 && id<65535; n++){
       var raw=client.getIndexConfig().loadData(32,id);
       if(raw==null) break;
       var in=new se.sandr.killcam.cache.io.InputStream(raw);
       for(;;){
         int op=in.u8();
         switch(op){
           case 5:
             int sprite=in.bigSmart();
             if(sprite>0 && sprite<65536) icons.add(hit.icon=sprite<<8);
             break;
           case 8: hit.blank=in.emptyString2(); break;
           case 9: hit.life=in.u16()*20; break;
           case 13: hit.baseline=in.readShort(); break;
           case 17: case 18:
             int bit=in.u16(),var=in.u16();
             id=op==18 ? in.u16() : -1;
             int end=in.u8();
             int value=bit<65535 ? client.getVarbitValue(bit) : var<65535 ? client.getVarpValue(var) : -1;
             if(value>=0 && value<=end){
               in.skip(value*2);
               id=in.u16();
             }
             continue variants;
           case 1: hit.font=in.bigSmart(); break;
           case 3: case 4: case 6: in.bigSmart(); break;
           case 2: in.skip(3); break;
           case 7: case 10: case 14: in.skip(2); break;
           case 11: break;
           case 12: in.skip(1); break;
           default: return;
         }
       }
     }
   } catch(RuntimeException unavailable){}
 }

 private void icons(int[][] list){
   for(int[] icon : list) if(icons.size()<128) icons.add(icon[0]<<8|icon[1]);
 }

 private void animate(Object key,Pose p,int prev,int time){
   add(p);
   if(time>=0 && world.bytes+256<=budget) world.observe(key,p,prev,time);
 }

 private void addActor(Object key,int id,ActorData a,int prev,int time){
   animate(key,actor(id,a),prev,time);
   if(a.spots!=null) for(var s : a.spots) add(effect(s.id,s.frame));
 }

 private void add(Pose pose){
   if(bases.size()<4096) bases.add(pose.base());
   if(frames.size()<8192 &&(pose.seq>=0 || pose.frame>0)) frames.add(pose);
 }

 private void icon(int key){
   var image=sprites.getSprite(key>>>8,key&255);
   if(image==null) return;
   int w=image.getWidth(),h=image.getHeight();
   if(w<=160 && h<=96 && reserve(w*h*4L+512)) world.icons.put(key,image);
 }

 boolean advance(){
   try{
     long now=System.nanoTime(),end=now+3_000_000;
     if(now-started>18_000_000_000L || client.getRevision()!=clip.revision) return true;
     lighting(client);
     while(map<world.ground.length){
       try{
         if(!world.ground[map].load(end,this)) return false;
       } catch(RuntimeException unavailable){}
       map++;
       if(System.nanoTime()>=end) return false;
     }
     if(!staged){
       PovPaint.loadFonts(client);
       for(var g : world.ground) for(var p : g.props) add(plain(p.type,p.id));
       world.hits.forEach(this::hitIcon);
       pending.addAll(bases);
       pending.addAll(frames);
       bases.clear();
       frames.clear();
       staged=true;
     }
     var it=icons.iterator();
     while(it.hasNext()){
       try{ icon(it.next()); }
       catch(RuntimeException missing){}
       it.remove();
       if(System.nanoTime()>=end) return false;
     }
     if(round==0) round=pending.size();
     while(round>0){
       var pose=pending.remove();
       try{ load(pose); }
       catch(Missing cold){
         if(now-started<5_000_000_000L) pending.add(pose);
       } catch(RuntimeException unsupported){}
       round--;
       if(System.nanoTime()>=end) return false;
     }
     return pending.isEmpty() && ready(end);
   } catch(RuntimeException failed){
     return true;
   }
 }
}
