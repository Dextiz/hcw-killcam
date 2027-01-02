package se.sandr.killcam;

import java.util.*;
import static java.lang.System.nanoTime;
import net.runelite.api.Client;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.SpriteManager;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.ReplayScene.World;

final class AssetJob extends SceneArt{
private final SpriteManager sprites;
private final int preview;
private final long started=nanoTime();
private final Set<Pose>bases=new LinkedHashSet<>(),frames=new LinkedHashSet<>();
private final Set<Integer>icons=new LinkedHashSet<>();
private int map,round,loot;
private boolean staged;

AssetJob(Client client,SpriteManager sprites,ReplayClip clip,long budget,int preview){
 super(client,clip,new World(clip),budget);
 this.sprites=sprites; this.preview=preview;
 if(preview<0) bar(30);
 int prev=-1;
 for(var frame: samples(clip.frames)){
   var s=frame.state;
   int time=s.visible?frame.time:-1;
   if(preview<0&&s.hit!=null&&world.hits.size()<32)
     world.hits.computeIfAbsent(ReplayClip.hitsplatId(s.hit),id->new Hit());
   addActor(-1,~frame.look,s.actor,prev,time);
   var npc=s.npc;
   if(npc!=null){
     if(preview<0&&npc.hp>=0) bar(npc.scale);
     addActor(ReplayScene.opponent(npc),npc.id,npc.actor,prev,time);
   }
   prev=frame.time;
   if(preview<0&&s.shot!=null) projectile(s.shot.id);
 }
 if(preview>=0) for(var f: clip.frames){
   var shot=f.state.shot;
   if(shot!=null&&visible(f.time+shot.delay,shot.duration)) projectile(shot.id);
 }
 if(preview<0) for(var row: clip.overheads){
   icons(row.icons.player);
   icons(row.icons.npc);
 }
 prev=-1;
 for(var row: samples(clip.crowd.frames)){
   for(var m: row.members) addActor(m.key,m.model,m.actor,prev,row.time);
   prev=row.time;
 }
 for(var s: clip.crowd.shots) if(visible(s.time+s.delay,s.duration)) projectile(s.effect);
 if(clip.pov!=null) for(var row: clip.pov.rows(Timeline.PROJECTILE))
   if(visible(row.t,75)) projectile(row.v[Trajectories.EFFECT]);
 prev=-1;
 for(var row: samples(clip.arena.frames)){
   var v=row.snapshot;
   for(var p: v.props) if(p.model>=0) animate(p.key,prop(p),prev,row.time);
   for(var p: v.floor) add(plain(p.type,p.id));
   for(var p: v.storms) animate(-3-p.index,storm(p),prev,row.time);
   prev=row.time;
   for(var p: v.impacts) add(effect(p.id,p.frame));
 }
 for(var d: clip.loot.drops) if(preview<0||d.visible(preview)) add(item(d));
}

private <T>List<T>samples(ReplayClip.Track<T> track){
 if(preview<0) return track;
 int i=Math.max(0,track.at(preview));
 return track.subList(i,Math.min(track.size(),i+2));
}

private boolean visible(int start,int duration){
 return preview<0 || preview>=start && preview<=start+duration;
}

private void projectile(int id){
 add(effect(id,0));
 if(world.phases.size()<64) world.phases.put(id,null);
}

private void bar(int scale){
 int id=ReplayScene.barId(scale);
 icons.add(id<<8); icons.add((id+1)<<8);
}

static final class Hit{
 int icon,life=1000,baseline,font;
 boolean blank;
}

private void hitIcon(int id,Hit hit){
 try{
   variants: for(int n=0;n<4&&id>=0&&id<65535;n++){
     var in=new se.sandr.killcam.cache.io.InputStream(raw(32,id));
     for(;;){
       int op=in.u8();
       switch(op){
         case 5:
           int sprite=in.bigSmart();
           if(sprite>0&&sprite<65536) icons.add(hit.icon=sprite<<8);
           break;
         case 8: hit.blank=in.emptyString2(); break;
         case 9: hit.life=in.u16()*20; break;
         case 13: hit.baseline=in.readShort(); break;
         case 17: case 18:
           int bit=in.u16(),var=in.u16();
           id=op==18?in.u16():-1;
           int end=in.u8();
           int value=bit<65535?client.getVarbitValue(bit):var<65535?client.getVarpValue(var):-1;
           if(value>=0&&value<=end){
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
 for(int[] icon: list) if(icons.size()<128) icons.add(icon[0]<<8|icon[1]);
}

private void animate(Object key,Pose p,int prev,int time){
 add(p);
 if(preview<0&&time>=0&&world.bytes+256<=budget) world.observe(key,p,prev,time);
}

private void addActor(Object key,int id,ActorData a,int prev,int time){
 animate(key,actor(id,a),prev,time);
 if(a.spots!=null) for(var s: a.spots) add(effect(s.id,s.frame));
}

private void add(Pose pose){
 if(bases.size()<4096) bases.add(pose.base());
 if(frames.size()<8192 &&(pose.seq>=0 || pose.frame>0)) frames.add(pose);
}

private void icon(int key){
 var image=sprites.getSprite(key>>>8,key&255);
 if(image==null) return;
 int w=image.getWidth(),h=image.getHeight();
 if(w<=160&&h<=96&&reserve(w*h*4L+512)) world.icons.put(key,image);
}

boolean advance(ItemManager items){
 try{
   long now=nanoTime(),end=now+1_000_000*(clip.extended!=null&&clip.extended.full
      ?budget==Engine.MODEL_BUDGET?6:4:3);
   if(now-started>18_000_000_000L||client.getRevision()!=clip.revision) return true;
   lighting(client);
   while(map<world.ground.length){
     if(preview>=0&&map!=clip.sceneAt(preview)){ map++; continue;}
     try{
       if(!world.ground[map].load(end,this,preview>=0)) return false;
     } catch(RuntimeException unavailable){}
     map++;
     if(nanoTime()>=end) return false;
   }
   while(preview<0&&loot<clip.loot.drops.size()){
     var d=clip.loot.drops.get(loot++);
     if(d.id<client.getItemCount()) try{
       var item=items.getItemComposition(d.id);
       d.stackable=item.isStackable();
       d.price(Math.max(items.getItemPrice(d.id),item.getHaPrice()));
     } catch(RuntimeException unavailable){}
     if(nanoTime()>=end) return false;
   }
   if(!staged){
     if(preview<0) HudPaint.loadFonts(client);
     for(var g: world.ground) for(var p: g.props) add(plain(p.type,p.id));
     world.hits.forEach(this::hitIcon);
     pending.addAll(bases); pending.addAll(frames);
     bases.clear(); frames.clear();
     staged=true;
   }
   var it=icons.iterator();
   while(it.hasNext()){
     try{ icon(it.next());}
     catch(RuntimeException missing){}
     it.remove();
     if(nanoTime()>=end) return false;
   }
   if(round==0) round=pending.size();
   while(round>0){
     var pose=pending.remove();
     try{ load(pose);}
     catch(Missing cold){
       if(now-started<5_000_000_000L) pending.add(pose);
     } catch(RuntimeException unsupported){}
     round--;
     if(nanoTime()>=end) return false;
   }
   return pending.isEmpty()&&ready(end);
 } catch(RuntimeException failed){
   return true;
 }
}
}
