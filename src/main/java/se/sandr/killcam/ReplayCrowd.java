package se.sandr.killcam;

import java.util.List;
import lombok.*;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.ReplayClip.Track;

final class ReplayCrowd{
 static final int STANDARD_PER_TYPE=10,NPC_LIMIT=50,PLAYER_LIMIT=50;
 static final int ACTOR_LIMIT=NPC_LIMIT+PLAYER_LIMIT,SAMPLE_MS=100;
 static final int MAX_SNAPSHOTS=ReplayClip.LENGTH/SAMPLE_MS+ReplayClip.MAX_SCENE_CHANGES+2;
 static final int LEGACY_SHOTS=350,MAX_SHOTS=700;

 final Track<Frame>frames=new Track<>(row -> row.time);
 final Track<Shot>shots=new Track<>(row -> row.time);

 boolean empty(){ return frames.isEmpty() && shots.isEmpty(); }

 void addVisibleFrame(int time,List<Member>visible){
   if(visible.isEmpty() &&(frames.isEmpty() || frames.last().members.length==0)) return;
   observe(time,visible);
 }

 void observe(int time,List<Member>visible){
   frames.update(new Frame(time,visible.toArray(new Member[0])));
 }

 @AllArgsConstructor
 static final class Observation{
   final int key,npc;
   final CacheRequest.Look look;
   final ActorData actor;
   final String combatant;
   final long observedAt;
   final String localLabel;
   final int combatLevel;

   Observation(int key,int npc,CacheRequest.Look look,ActorData actor,String combatant,long observedAt){
     this(key,npc,look,actor,combatant,observedAt,null,0);
   }

   boolean foughtBetween(long start,long end){
     return combatant!=null && observedAt>=start && observedAt<=end;
   }
 }

 @AllArgsConstructor
 static final class Member{
   final int key,model;
   final ActorData actor;
 }

 @AllArgsConstructor
 static final class Frame{
   final int time;
   final Member[] members;

   int playerIndex(int key){
     for(int i=0; i<members.length; i++)
       if(members[i].key==key && members[i].model<0) return i;
     return -1;
   }

   Member player(int key){
     int slot=playerIndex(key);
     return slot<0 ? null : members[slot];
   }
 }

 @AllArgsConstructor(access=AccessLevel.PACKAGE)
 static final class Shot{
   static final int TILE=-1,LOCAL=-2;
   @With final int time;
   final int effect,delay,duration,fromX,fromY,toX,toY;
   final String combatant;
   final boolean npcShot;
   @With final int target;

   Shot(int time,int effect,int delay,int duration,int fromX,int fromY,int toX,int toY,String combatant){
     this(time,effect,delay,duration,fromX,fromY,toX,toY,combatant,false,TILE);
   }
 }
}
