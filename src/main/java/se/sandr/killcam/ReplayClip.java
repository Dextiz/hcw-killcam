package se.sandr.killcam;

import static se.sandr.killcam.Crowd.*;
import static se.sandr.killcam.Codec.*;
import java.io.*;
import java.util.*;
import java.util.function.*;
import lombok.*;
import se.sandr.killcam.CacheRequest.Look;
import se.sandr.killcam.KillCamRuntime.*;
import static java.lang.Math.*;

final class ReplayClip{
static final int BEFORE=10_000,AFTER=4_000,LEGACY_BEFORE=7_000,LENGTH=BEFORE+AFTER;
static final int MAX_FRAMES=1024,LEGACY_LOOKS=64,MAX_LOOKS=256,MAX_CHANGES=7;

String name;
Timeline pov;
boolean partialView;
long recordedAt=Long.MIN_VALUE;
UUID playedId;
Extended extended;
Map<Object,Integer> groups;
boolean minigame;
Integer playedFingerprint;
int kind=ReplayDetails.HCW;
final Loot loot=new Loot();
final Levels levels=new Levels();
final ReplayNames names=new ReplayNames(),sharedNames=new ReplayNames();
String pkVictim;
static final class Score{
 volatile boolean credited;
 volatile long gp=-1;
 int hit=-1;
}
Score score=new Score();
Items items;
boolean test,normalWorld,localMotion,tenFour,unconfirmed,rich,publicTrack,remote;
int firstTime,playbackOffset;

int startWith(ReplayClip other){ return max(firstTime,other.firstTime-other.playbackOffset);}
int endWith(ReplayClip other){ return min(endTime(),other.endTime()-other.playbackOffset);}

boolean hasRealView(){ return pov!=null&&pov.hasCamera();}

// Shared read-only default. Legacy frames carry their own recorded angles.
private static final int[] STANDARD_CAMERA={0,320,2050};
static int[] standardCamera(){ return STANDARD_CAMERA;}
int revision,duration=LENGTH;
Stats stats;
RecordedProfile profile;
int listedTotal;
LocalBankValue.Report bank;
Location origin;
final Track<Location>transitions=new Track<>(row->row.time);
final List<Look>looks=new ArrayList<>();
final Track<Frame>frames=new Track<>(row->row.time);
final Track<Overheads>overheads=new Track<>(row->row.time);
final Crowd crowd=new Crowd();
final Arena arena=new Arena();
final Map<Integer,String>combatants=new HashMap<>();
String killer;

enum Format{ COMPACT,SCENE,FULL }

ReplayClip(){}

byte[] project(Map<String,Integer>fighters,Format format) throws IOException{
 check(isOwnRecording(),"expected own recording");
 return new ReplayClip().new Projection(this,fighters).encode(format);
}

int copyLook(ReplayClip source,int[] index,int id){
 if(index[id]==0){
   looks.add(source.looks.get(id));
   index[id]=looks.size();
 }
 return index[id]-1;
}

private final class Projection{
 final ReplayClip source;
 final ReplayDetails details;
 final Map<String,Integer>fighters;
 final Map<Integer,Integer>npcs=new HashMap<>();
 final List<Member>visible=new ArrayList<>();
 final BitSet shown=new BitSet(),players=new BitSet();
 final int[] index;
 int stride=1,cap,level;

 Projection(ReplayClip source,Map<String,Integer>fighters) throws IOException{
   this.source=source; this.fighters=fighters;
   details=new ReplayDetails(source);
   index=new int[source.looks.size()];
   name=source.name; pkVictim=source.pkVictim;
   revision=source.revision; origin=source.origin;
   tenFour=source.tenFour;
   bank=pkVictim==null?source.bank:null;
   transitions.addAll(source.transitions);
   overheads.addAll(source.overheads);
   rich=localMotion=publicTrack=true;
   firstTime=source.firstTime; items=source.items;
 }

 byte[] encode(Format format) throws IOException{
   boolean scene=format!=Format.COMPACT;
   int limit=scene?LOCAL_LIMIT:LIMIT;
   var labels=ReplayNames.fighters(source,fighters);
   int budget=limit-labels.bytes();
   var packet=new Wire(ReplayClip.this);
   if(format!=Format.FULL) packet.impactLimit=Arena.LEGACY_IMPACTS;
   int[] limits={PLAYER_LIMIT,PLAYER_LIMIT,PLAYER_LIMIT,PLAYER_LIMIT,PLAYER_LIMIT/2,PLAYER_LIMIT/5,2,0,0};
   for(level=0;level<limits.length;level++){
     cap=limits[level];
     byte[] result=attempt(packet,budget);
     if(result!=null){
       byte[] events=labels.share(players,result,limit);
       return details.encode(events,labels,limit,scene);
     }
     if(level>0) stride=min(64,stride*2);
   }
   throw new IOException("Replay exceeds the relay budget");
 }

 private byte[] attempt(Wire packet,int budget) throws IOException{
   npcs.clear();
   Arrays.fill(index,0);
   players.clear(); frames.clear();
   arena.frames.clear(); crowd.frames.clear();
   crowd.shots.clear(); looks.clear();
   for(int i=0;i<source.frames.size();i++){
     var row=source.frames.get(i);
     if(i%stride!=0&&i<source.frames.size()-1&&!important(row,source.frames.get(i-1))) continue;
     var state=row.state;
     var npc=state.npc;
     if(npc!=null&&npc.actorKey>=0){
       state=state.copy();
       state.npc=npc.copy(); state.npc.actorKey=npcKey(npc.actorKey);
     }
     int id=copyLook(source,index,row.look);
     frames.add(id==row.look&&state==row.state?row:new Frame(row.time,id,state));
   }
   if(level<7) for(var frame:source.arena.frames){
     var scene=frame.snapshot;
     arena.observe(frame.time,level==0?scene:new Arena.Snapshot(
         scene.floor,scene.storms,level<2?scene.impacts:List.of()));
   }
   if(cap>0) copyCrowd();
   retargetHits((time,key)->{
     int slot=playerSlot(key);
     return slot>=0&&players.get(slot)?slot:-1;
   });
   copyShots();
   if(!validRelayPayload(ReplayClip.this,players)) return null;
   details.targets(ReplayClip.this);
   int room=budget-details.reserve();
   if(room<=0) return null;
   try{
     return packet.encode(room,null,true);
   } catch(IOException overBudget){
     return null;
   }
 }

 private int npcKey(int key){ return npcs.computeIfAbsent(key,ignored->PLAYER_LIMIT+npcs.size());}

 private boolean important(Frame frame,Frame previous){
   var now=frame.state;
   var last=previous.state;
   if(frame.time==source.eventTime()||frame.look!=previous.look||now.hit!=null||now.shot!=null
      ||now.hp!=last.hp||now.visible!=last.visible||now.max_hp!=last.max_hp
       || stride<=4 && now.actor.seq!=last.actor.seq) return true;
   var npc=now.npc;
   var old=last.npc;
   if(npc!=old &&(npc==null || old==null || npc.id!=old.id || npc.hp!=old.hp || npc.scale!=old.scale
       || stride<=4 && npc.actor.seq!=old.actor.seq)) return true;
   return source.startsScene(frame.time);
 }

 private int playerSlot(int key){
   String fighter=source.combatants.get(key);
   int slot=fighter==null?-1:fighters.getOrDefault(fighter,-1);
   return slot<cap?slot:-1;
 }

 private void copyCrowd(){
   var input=source.crowd.frames;
   var guests=new HashMap<Integer,Integer>();
   var occupied=new BitSet();
   var present=new BitSet();
   int every=min(stride,4);
   int[] keys=new int[ACTOR_LIMIT],previous=new int[cap],bars=new int[cap];
   for(int i=0;i<input.size();i++){
     var frame=input.get(i);
     int time=frame.time;
     boolean keep=i%every==0||i+1==input.size()||time==source.eventTime()
        ||frame.members.length==0||source.sceneAt(time)!=source.sceneAt(input.get(i-1).time);
     var primary=source.stateAt(time).npc;
     int count=primary==null?0:1;
     visible.clear(); shown.clear();
     present.clear();
     for(var m:frame.members) if(m.model<0) present.set(m.key);
     guests.keySet().removeIf(k->!present.get(k));
     occupied.clear();
     for(int slot:guests.values()) occupied.set(slot);
     Arrays.fill(bars,-1);
     for(var member:frame.members){
       int key=member.key;
       if(member.model>=0){
         if(count>=cap || primary!=null && primary.actorKey==key) continue;
         count++;
       } else {
         key=playerSlot(key);
         if(key<0){
           key=guests.getOrDefault(member.key,-1);
           if(key<0){
             key=occupied.previousClearBit(min(cap,STANDARD_PER_TYPE)-1);
             if(key<fighters.size()) key=occupied.nextClearBit(max(STANDARD_PER_TYPE,fighters.size()));
             if(key>=cap) continue;
             guests.put(member.key,key);
             occupied.set(key);
           }
         }
         if(shown.get(key)) continue;
         shown.set(key);
         bars[key]=member.actor.healthBar;
         keep|=member.actor.barDelay>0;
       }
       keys[visible.size()]=key;
       visible.add(member);
     }
     // Only retained rows can allocate public NPC or appearance identifiers.
     if(!keep&&Arrays.equals(previous,bars)) continue;
     int[] swap=previous;
     previous=bars; bars=swap;
     players.or(shown);
     for(int j=0;j<visible.size();j++){
       Member member=visible.get(j);
       int key=member.model<0?keys[j]:npcKey(member.key);
       int model=member.model<0?~copyLook(source,index,~member.model):member.model;
       if(key!=member.key||model!=member.model) visible.set(j,new Member(key,model,member.actor));
     }
     crowd.addVisibleFrame(time,visible);
   }
 }

 private void copyShots(){
   if(level>=8) return;
   int limit=level==7?LEGACY_SHOTS:MAX_SHOTS;
   for(var shot:source.crowd.shots){
     if(crowd.shots.size()>=limit) break;
     int target=shot.target;
     if(shot.npcShot){
       if(target>=0) target=npcs.getOrDefault(target,Shot.TILE);
     } else {
       if(shot.combatant==null) continue;
       Integer fighter=fighters.get(RecentDeaths.playerKey(shot.combatant));
       if(fighter==null||fighter>=cap) continue;
       if(target>=0) target=fighter;
     }
     crowd.shots.add(shot.withTarget(target));
   }
 }
}

int outfit(Look look,int limit){
 int index=looks.indexOf(look);
 if(index>=0) return index;
 if(looks.size()>=limit) return -1;
 looks.add(look);
 return looks.size()-1;
}

boolean isOwnRecording(){ return rich&&!publicTrack&&!remote&&eligibleForRelay(this);}

boolean localOnly(){ return unconfirmed || normalWorld &&(pkVictim!=null || kind==ReplayDetails.HCW);}

boolean isOwnDeath(){ return pkVictim==null &&(localOnly() || isOwnRecording());}

String deceased(){ return pkVictim==null?name:pkVictim;}

@AllArgsConstructor
static final class Location{
 final int time,plane,x,y;
 final int[] chunks;
 final Instance instance;

 Location(int time,int plane,int x,int y,int[] chunks){ this(time,plane,x,y,chunks,null);}
}

@AllArgsConstructor
static final class Frame{
 final int time,look;
 final State state;
}

// Resolve only after the visible roster is complete. A rejected player
// hitsplat must not turn into damage to the local player.
void retargetHits(IntBinaryOperator target){
 for(int i=0;i<frames.size();i++){
   var frame=frames.get(i);
   var state=frame.state;
   if(state.hitTarget<0) continue;
   int key=target.applyAsInt(frame.time,state.hitTarget);
   if(key==state.hitTarget) continue;
   State copy=state.copy();
   copy.hitTarget=key;
   if(key<0) copy.hit=null;
   frames.set(i,new Frame(frame.time,frame.look,copy));
 }
}

@AllArgsConstructor
static final class Overheads{
 final int time;
 final OverheadData icons;
}

@AllArgsConstructor
static final class Track<T> extends ArrayList<T>{
 final ToIntFunction<T>timestamp;

 int at(int time){
   int lo=0,hi=size();
   while(lo<hi){
     int mid=(lo+hi)/2;
     if(timestamp.applyAsInt(get(mid))<=time) lo=mid+1;
     else hi=mid;
   }
   return lo-1;
 }

 T atOrBefore(int time){
   int i=at(time);
   return i<0?null:get(i);
 }
 T last(){ return isEmpty()?null:get(size()-1);}
 int lastTime(){ return isEmpty()?-1:timestamp.applyAsInt(last());}
 void update(T event){
   if(!isEmpty()&&lastTime()==timestamp.applyAsInt(event)) set(size()-1,event);
   else add(event);
 }
}

int eventTime(){ return duration!=LENGTH?5000:tenFour?BEFORE:LEGACY_BEFORE;}
int previewTime(){ return max(firstTime,min(endTime()-1,eventTime()-1200));}

int endTime(){
 if(!rich||!tenFour||frames.isEmpty()) return duration;
 int last=frames.lastTime(),tolerance=2*SAMPLE_MS;
 if(duration-last<=tolerance) return duration;
 if(pov!=null) last=max(last,pov.lastObservation());
 last=max(last,max(crowd.frames.lastTime(),crowd.shots.lastTime()));
 last=max(last,max(arena.frames.lastTime(),overheads.lastTime()));
 var skills=levels.atSample(duration);
 if(skills!=null) last=max(last,skills.time);
 for(var drop:loot.drops) last=max(last,drop.end<=duration?drop.end:drop.start);
 return duration-last<=tolerance?duration:max(eventTime(),last);
}

boolean startsScene(int time){
 var scene=transitions.atOrBefore(time);
 return scene!=null&&scene.time==time;
}

int frameAt(int time){ return max(0,frames.at(time));}

void restoreEquipment(){
 boolean timed=pov!=null&&pov.total(Timeline.GEAR)>0;
 int[] snapshot=timed||items==null?null:items.equipment;
 if(frames.isEmpty() || !timed && snapshot==null) return;
 if(!timed){
   // A single snapshot cannot date a gear switch.
   snapshot=snapshot.clone();
   int[] first=looks.get(frames.get(0).look).slots;
   for(var frame:frames){
     int[] slots=looks.get(frame.look).slots;
     if(slots==first) continue;
     for(int i=0;i<Items.WORN.length;i++){
       int slot=Items.WORN[i];
       if(slot>=first.length||slot>=slots.length||slots[slot]!=first[slot]) snapshot[i*2]=-1;
     }
   }
 }
 int previous=-1,model=-1;
 int[] last=null;
 for(int i=0;i<frames.size();i++){
   var f=frames.get(i);
   int[] gear=timed?pov.at(Timeline.GEAR,f.time):snapshot;
   if(f.look!=previous||gear!=last){
     var source=looks.get(f.look);
     var worn=source.equipped(gear);
     model=worn==source?f.look:outfit(worn,MAX_LOOKS);
     previous=f.look; last=gear;
   }
   if(model>=0&&model!=f.look) frames.set(i,new Frame(f.time,model,f.state));
 }
}

State stateAt(int time){ return frames.get(frameAt(time)).state;}

@AllArgsConstructor
static final class Health{
 final int hp,max;
}

private Timeline.Row vitalAt(int time){ return pov==null?null:pov.row(Timeline.VITAL,time);}

Health healthAt(int time){ return healthAt(time,vitalAt(time));}

Health healthAt(int time,Timeline.Row vital){
 int i=frameAt(time);
 Frame frame=frames.get(i);
 var state=frame.state;
 int marker=eventTime();
 if(pkVictim==null&&frame.time==marker){
   for(;i>=0&&frames.get(i).time==frame.time;i--)
     if(frames.get(i).state.hp==0) return new Health(0,state.max_hp);
 }
 if(Timeline.validOrb(vital,0)&&vital.t>frame.time){
   if(pkVictim==null&&!test&&state.hp==0&&frame.time>marker
      &&vital.t-marker<SAMPLE_MS&&sceneAt(time)==0)
     return new Health(0,state.max_hp);
   return new Health(vital.v[0],vital.v[1]);
 }
 return new Health(state.hp,state.max_hp);
}

Levels.State displayLevels(int time){
 var sample=levels.atSample(time);
 if(sample==null) return null;
 var vital=vitalAt(time);
 var health=frames.isEmpty()?null:healthAt(time,vital);
 return sample.state.withVitals(health==null?-1:health.hp,health==null?-1:health.max,
     sample.usePrayerOrb(vital)?vital.v:null);
}

int sceneAt(int time){ return transitions.at(time)+1;}

Location location(int scene){ return scene==0?origin:transitions.get(scene-1);}

OverheadData overheadAt(int time){
 var row=overheads.atOrBefore(time);
 return row==null?null:row.icons;
}

static int hitsplatId(int[] hit){
 int type=hit[0];
 if(type==0||type==1) return hit[1]==0?12:16;
 return type<0?-type-1:type-2;
}

static boolean hitsNpc(int[] hit){ return hit[0]==1||hit[0]<0;}

// The recorder holds the marker until sealing. Nothing in a sealed replay
// refers back to the rolling window, the marker or the ranking request.
ReplayClip(Sample marker,String victim,int victimTotal){
 recordedAt=marker.time; groups=marker.groups;
 minigame=marker.minigame; tenFour=true;
 name=marker.name; kind=marker.kind;
 pkVictim=victim; revision=marker.revision;
 stats=marker.stats; items=marker.items;
 listedTotal=victimTotal;
 bank=victim==null?marker.bank:null;
 normalWorld=!marker.hcw;
 if(marker.score!=null) score=marker.score;
 if(normalWorld&&victim!=null) kind=ReplayDetails.HCW;
 origin=marker.location(0);
}

void record(Deque<Sample>rows,Sample marker){
 long start=recordedAt-BEFORE;
 boolean crowded=rows.size()>LEGACY_LOOKS;
 Sample anchor=null;
 while(rows.getFirst().time<start) anchor=rows.removeFirst();
 while(rows.getLast().time>recordedAt+AFTER) rows.removeLast();

 // Reserve room for the local wardrobe before spectators can fill the table.
 int changes=0,lookLimit=MAX_LOOKS-LEGACY_LOOKS;
 Look previous=null;
 boolean expanded=false;
 for(Sample sample:rows){
   var actors=sample.crowd;
   expanded|=sample.crowdShot!=null||actors!=null
       &&(actors.length>1 || actors.length==1 &&(actors[0].look!=null || sample.state.npc==null
          ||actors[0].key!=sample.state.npc.actorKey));
   if(crowded &&(previous==null || !sample.look.equals(previous))){
     previous=sample.look;
     changes++;
   }
   if(expanded &&(!crowded || changes>=LEGACY_LOOKS)) break;
 }
 if(changes>=LEGACY_LOOKS){
   lookLimit=MAX_LOOKS;
   outfit(marker.look,MAX_LOOKS);
   for(Sample sample:rows) outfit(sample.look,MAX_LOOKS);
 }
 if(anchor!=null&&rows.getFirst().time>start) rows.addFirst(anchor);

 // All tracks share the same cut and availability. Keep the seed pose,
 // never an earlier hit or projectile.
 var piles=new Loot.Recorder();
 var icons=new OverheadData();
 Observation[] previousCrowd=null;
 var visible=new ArrayList<Member>();
 for(var event:rows){
   int time=(int)max(0,event.time-start),look=outfit(event.look,MAX_LOOKS);
   var last=frames.last();
   if(look<0) look=last==null?0:last.look;
   var state=event.state;
   if(event.time<start) state=state.quiet(state.visible);
   if(event.ownHit&&state.hit!=null&&state.hitTarget>=0) score.hit=max(score.hit,state.hit[1]);
   int age=time-BEFORE;
   boolean stillDead=age>0&&age<SAMPLE_MS&&sceneAt(time)==0
       &&(state.hp==0 || state.hit!=null && state.hitTarget<0 && !hitsNpc(state.hit))
      &&last!=null&&last.state.hp==0;
   boolean dead=pkVictim==null && !test &&(age==0 || stillDead);
   if(dead&&state.hp!=0) state=state.dead(state.visible);
   frames.add(new Frame(time,look,state));

   var skills=event.sceneCut?null:event.levels;
   var prior=levels.at(time);
   if(skills==null?dead:prior!=null&&skills.total<prior.total) skills=prior;
   levels.observe(time,dead&&skills!=null?skills.withVitals(0,-1,null):skills);
   piles.observe(this,time,state.visible?event.loot:List.of());
   if(event.arena!=null &&(event.rich || pkVictim==null))
     arena.observe(time,state.visible?event.arena:Arena.Snapshot.EMPTY);
   if(!event.overheads.equals(icons)){
     icons=event.overheads;
     overheads.update(new Overheads(time,icons));
   }
   if(!expanded) continue;
   var actors=event.crowd;
   if(actors!=null && actors!=previousCrowd &&(actors.length>0 || !crowd.frames.isEmpty()))
     roster(event,time,lookLimit,visible);
   previousCrowd=actors;
   if(!event.sceneCut&&event.time>=start&&event.crowdShot!=null&&crowd.shots.size()<MAX_SHOTS)
     crowd.shots.add(event.crowdShot.withTime(time));
 }
 retargetHits((time,key)->{
   var frame=crowd.frames.atOrBefore(time);
   return frame!=null&&frame.player(key)!=null&&sceneAt(frame.time)==sceneAt(time)?key:-1;
 });
 combatants.replaceAll((key,name)->RecentDeaths.playerKey(name));
 loot.finish();
 firstTime=frames.get(0).time;
 if(marker.pov!=null){
   pov=marker.pov.take(start,firstTime);
   partialView=pov==null||pov.row(Timeline.CAM,firstTime)==null;
 }
 if(stats!=null||!levels.empty()) stats=Stats.forClip(this);
 if(stats!=null){
   profile=stats.snapshot();
   if(pkVictim==null) listedTotal=stats.total;
 }
 rich=localMotion=firstTime>0||marker.rich;
}

private void roster(Sample sample,int time,int lookLimit,List<Member>visible){
 var roster=crowd.frames;
 int last=roster.lastTime();
 boolean sampleAll=last<0||last==time||last/SAMPLE_MS!=time/SAMPLE_MS
    ||sceneAt(last)!=sceneAt(time)||needsCombatFrame(sample,time);
 visible.clear();
 for(var entry:sample.crowd){
   int key=entry.key;
   if(entry.look!=null&&time<=BEFORE&&entry.foughtBetween(recordedAt-BEFORE,sample.time))
     combatants.put(key,entry.combatant);
   if(!sampleAll){
     if(entry.look==null) continue;
     var previous=roster.last();
     int slot=previous.playerIndex(key);
     if(slot>=0){
       var old=previous.members[slot];
       int fill=entry.actor.healthBar;
       if(fill>=0&&fill!=old.actor.healthBar)
         previous.members[slot]=new Member(key,old.model,old.actor.withBar(fill,time-last,old.actor.barAt(0)));
       continue;
     }
     if(key!=sample.state.hitTarget) continue;
   }
   int model=entry.npc;
   if(entry.look!=null){
     int look=outfit(entry.look,lookLimit);
     if(look<0) continue;
     model=~look;
     names.remember(key,entry.localLabel,entry.combatLevel);
   }
   var actor=entry.actor;
   if(!sampleAll&&actor.healthBar>=0) actor=actor.withBar(actor.healthBar,time-last,-1);
   var member=new Member(key,model,actor);
   if(sampleAll) visible.add(member);
   else {
     visible.clear();
     Collections.addAll(visible,roster.last().members);
     if(include(visible,member)) crowd.observe(last,visible);
   }
 }
 if(!sampleAll) return;
 if(time==last&&!startsScene(time)){
   for(int i=frames.size()-2;i>=0;i--){
     Frame frame=frames.get(i);
     if(frame.time!=time) break;
     var hit=roster.last().player(frame.state.hitTarget);
     if(hit!=null) include(visible,hit);
   }
 }
 if(time==last||roster.size()<MAX_SNAPSHOTS) crowd.observe(time,visible);
}

private static boolean include(List<Member>visible,Member member){
 int players=0;
 for(Member present:visible){
   if(present.key==member.key) return false;
   if(present.model<0) players++;
 }
 return players<PLAYER_LIMIT&&visible.add(member);
}

private boolean needsCombatFrame(Sample event,int time){
 int reserved=crowd.frames.size()+LENGTH/SAMPLE_MS-time/SAMPLE_MS+transitions.size()-sceneAt(time);
 if(reserved>=MAX_SNAPSHOTS) return false;
 var previous=crowd.frames.last();
 var primary=stateAt(previous.time).npc;
 if(primary!=null&&primary.actorKey>=0
     &&(event.state.npc==null || primary.actorKey!=event.state.npc.actorKey)) return true;
 int bars=0;
 for(var member:previous.members)
   if(member.model<0&&member.actor.healthBar>=0) bars++;
 for(int i=0;i<event.crowd.length;i++){
   var entry=event.crowd[i];
   var actor=entry.actor;
   if(entry.look==null){
     if(i>=previous.members.length || primary!=null && entry.key==primary.actorKey) continue;
     var old=previous.members[i];
     if(old.key!=entry.key) continue;
     var prior=old.actor;
     if(reserved<LENGTH/SAMPLE_MS&&actor.changedFrom(prior)) return true;
     if(bars==0 &&(prior.seq!=actor.seq || prior.spots==null && actor.spots!=null)) return true;
     continue;
   }
   var member=previous.player(entry.key);
   if(member==null) continue;
   var prior=member.actor;
   if(prior.healthBar>=0) bars--;
   if(entry.key==event.state.hitTarget &&(prior.seq!=actor.seq || newEffects(prior.spots,actor.spots)
      ||!entry.look.equals(looks.get(~member.model)))) return true;
   if(actor.healthBar!=prior.healthBar &&(actor.healthBar<0 || prior.barDelay>0)) return true;
 }
 return bars>0;
}

private static boolean newEffects(Precision.Spot[] before,Precision.Spot[] now){
 return now!=null&&now.length>0&&!Arrays.equals(before,now);
}
}
