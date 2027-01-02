package se.sandr.killcam;

import static java.lang.Math.*;
import static se.sandr.killcam.ReplayClip.*;
import java.io.*;
import java.util.List;

final class Cut{
private static <T>List<T>rows(Track<T>track,int from,int to,boolean state){
 int i=track.at(from-1)+1,end=track.at(to-1)+1;
 if(state && i>0 && (i==end || track.timestamp.applyAsInt(track.get(i))>from)) i--;
 return track.subList(i,end);
}

static ReplayClip trim(ReplayClip c,int from,int to) throws IOException{
 Codec.check(c.tenFour&&!c.publicTrack&&!c.remote&&c.pkVictim==null
    &&from>=c.firstTime&&from<to&&to<=LENGTH,"Invalid edit");
 var cut=new ReplayClip();
 cut.rich=cut.tenFour=cut.localMotion=cut.test=true;
 cut.name=c.name; cut.kind=c.kind;
 cut.revision=c.revision; cut.normalWorld=c.normalWorld;
 cut.unconfirmed=c.unconfirmed; cut.firstTime=min(from,BEFORE);
 if(from<=BEFORE&&BEFORE<to){
   cut.items=c.items; cut.profile=c.profile;
 }
 var map=c.location(c.sceneAt(from));
 cut.origin=new Location(0,map.plane,map.x,map.y,map.chunks,map.instance);
 cut.transitions.addAll(rows(c.transitions,from+1,to,false));
 int[] ids=new int[c.looks.size()];
 for(var f:rows(c.frames,from,to,true))
   cut.frames.add(new Frame(f.time<from?cut.firstTime:f.time,cut.copyLook(c,ids,f.look),
       f.time<from?f.state.quiet(f.state.visible):f.state));
 // The wire marker outside the cut can only repeat a retained pose.
 if(cut.frames.get(0).time>BEFORE||to<=BEFORE){
   int i=from>BEFORE?0:cut.frames.size();
   var f=cut.frames.get(max(0,i-1));
   cut.frames.add(i,new Frame(BEFORE,f.look,f.state.quiet(f.state.visible)));
 }
 for(var f:rows(c.crowd.frames,from,to,true)){
   if(f.time<map.time) continue;
   var members=f.members.clone();
   for(int i=0;i<members.length;i++){
     var m=members[i];
     if(m.model>=0) continue;
     cut.names.remember(m.key,c.names.get(m.key),c.names.combat(m.key));
     var a=m.actor;
     if(f.time+a.barDelay>=to) a=a.withBar(a.previousBar,0,-1);
     else if(f.time<from&&a.barDelay>0) a=a.withBar(a.healthBar,max(0,a.barDelay+f.time-from),a.previousBar);
     members[i]=new Crowd.Member(m.key,~cut.copyLook(c,ids,~m.model),a);
   }
   cut.crowd.frames.add(new Crowd.Frame(max(from,f.time),members));
 }
 cut.crowd.shots.addAll(rows(c.crowd.shots,from,to,false));
 for(var f:rows(c.arena.frames,from,to,true)) if(f.time>=map.time) cut.arena.observe(max(from,f.time),f.snapshot);
 for(var f:rows(c.overheads,from,to,true)) if(f.time>=map.time) cut.overheads.add(new Overheads(max(from,f.time),f.icons));
 for(var s:rows(c.levels.samples,from,to,true)) cut.levels.observe(max(from,s.time),s.state);
 for(var d:c.loot.drops) if(d.end>from&&d.start<to)
   cut.loot.drops.add(new Loot.Drop(d.tile,d.id,d.amount,max(from,d.start),min(to,d.end)));
 if(c.pov!=null){
   var pov=new Timeline();
   for(int ch=0;ch<Timeline.COUNT;ch++)
     for(var r:rows(c.pov.rows(ch),from,to,!Timeline.event(ch)))
       pov.rows(ch).add(r.t<from?new Timeline.Row(from,r.v):r);
   if(pov.hasCamera()) cut.pov=pov;
 }
 return cut;
}
}
