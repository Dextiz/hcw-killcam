package se.sandr.killcam;

import static java.lang.Math.*;
import static net.runelite.api.gameval.SpotanimID.*;
import static se.sandr.killcam.PovProjectiles.*;
import static se.sandr.killcam.ReplayCrowd.*;
import static se.sandr.killcam.KillCamRuntime.*;

import java.util.*;
import net.runelite.api.*;
import net.runelite.api.coords.*;
import net.runelite.api.gameval.NpcID;
import se.sandr.killcam.ReplayPrecision.Spot;

@lombok.RequiredArgsConstructor
final class ReplayCrowdCapture{
 interface Listener{ void record(ShotData shot,Shot crowd,NPC opponent); }
 private final Listener listener;
 final Projectiles projectiles=new Projectiles();

 private static final int RANGE=12;
 private static final Observation[] EMPTY={};
 private static final long NO_COMBAT=Long.MIN_VALUE;

 private static final class Entry{
   int key=-1,generation;
   long fought=NO_COMBAT;
   Observation previous;

   boolean recent(long now){ return fought!=NO_COMBAT && now>=fought && now-fought<=ReplayClip.BEFORE; }
   boolean idle(){ return key<0 && fought==NO_COMBAT; }
 }

 private final IdentityHashMap<Actor,Entry>identities=new IdentityHashMap<>();
 private final ArrayList<Actor>actors=new ArrayList<>(ACTOR_LIMIT);
 private final long[] priorities=new long[ACTOR_LIMIT];
 private final ArrayDeque<Integer>shotCycles=new ArrayDeque<>();
 private final int[] dots=new int[PovTrack.WIDTHS[PovTrack.DOTS]];
 private int nextKey,combatCount,generation;
 private long nextSample,nextRoster;
 private WorldView view;
 private WorldPoint center;
 private NPC pinned;
 private Player fighter;
 private Observation[] snapshot=EMPTY;

 void reset(){
   identities.clear();
   combatCount=0;
   actors.clear();
   shotCycles.clear();
   center=null;
   view=null;
   pinned=null;
   fighter=null;
   nextSample=nextRoster=0;
   snapshot=EMPTY;
 }

 boolean needsSample(long now){ return !actors.isEmpty() && now>=nextSample; }
 void rosterChanged(){ nextRoster=0; }
 void sampleChanged(){ nextSample=0; }

 int key(Actor actor){
   var entry=identities.get(actor);
   return entry==null ? -1 : entry.key;
 }

 private Entry identify(Actor actor){
   var entry=identities.computeIfAbsent(actor,ignored -> new Entry());
   if(entry.key<0) entry.key=nextKey++&65535;
   return entry;
 }

 void recordDots(int team,PovTrack.Buffer out,long t){
   int n=0;
   for(var entry : identities.entrySet()){
     if(!(entry.getKey() instanceof Player) || n==dots.length) continue;
     int key=entry.getValue().key;
     if(key<0) continue;
     Player other=(Player) entry.getKey();
     int role=other.isFriend() ? 3 : team!=0 && team==other.getTeam() ? 4
         : other.isFriendsChatMember() ? 5 : other.isClanMember() ? 6 : 2;
     if(role==2) continue;
     dots[n++]=key;
     dots[n++]=role;
   }
   out.putPrefix(PovTrack.DOTS,t,dots,n);
 }

 boolean acceptShot(int cycle){
   while(!shotCycles.isEmpty() && cycle-shotCycles.getFirst()>ReplayClip.LENGTH/20) shotCycles.removeFirst();
   return shotCycles.size()<MAX_SHOTS && shotCycles.add(cycle);
 }

 boolean relevantHit(Player local,Player target,boolean mine){
   return target.getWorldView()==local.getWorldView()
       &&(mine || local.getInteracting()==target || target.getInteracting()==local)
       && distance(target,local.getWorldLocation())<=RANGE || recentlyFought(target,now());
 }

 boolean recentlyFought(Player target,long now){
   var entry=identities.get(target);
   return entry!=null && entry.recent(now) && target.getWorldView()==view;
 }

 private void markCombat(Entry entry,long now){
   if(entry.fought==NO_COMBAT){
     if(combatCount<2*PLAYER_LIMIT) combatCount++;
     else {
       Entry oldest=null;
       for(var candidate : identities.values())
         if(candidate.fought!=NO_COMBAT &&(oldest==null || candidate.fought<oldest.fought)) oldest=candidate;
       oldest.fought=NO_COMBAT;
       identities.values().removeIf(Entry::idle);
     }
   }
   entry.fought=now;
 }

 int playerTarget(Player player,Observation[] observed){
   int id=key(player);
   if(id>=0) for(var member : observed)
     if(member.key==id && member.look!=null) return id;
   return -1;
 }

 private void locate(Player local,WorldPoint position){
   if(center!=null && view==local.getWorldView() && center.distanceTo(position)<=RANGE) return;
   reset();
   center=position;
   view=local.getWorldView();
 }

 private void focus(Player player){
   fighter=player;
   if(key(player)<0) nextRoster=nextSample=0;
 }

 Observation[] sample(Player local,NPC primary,NpcData pose,long now,int cycle,Player hit){
   WorldPoint position=local.getWorldLocation();
   locate(local,position);
   if(hit!=null) focus(hit);
   if(primary!=pinned) nextRoster=nextSample=0;
   pinned=primary;
   if(now>=nextRoster){
     center=position;
     elect(local,now);
     if(actors.isEmpty() && snapshot.length>0) nextSample=0;
     nextRoster=now+1200;
   }
   if(now<nextSample){
     if(fighter==null) return snapshot;
     var entry=identities.get(fighter);
     if(entry!=null && entry.previous!=null &&(hit==null
         || hit.getWorldView()==view && distance(hit,position)<=RANGE)){
       for(int i=0; i<snapshot.length; i++) if(snapshot[i]==entry.previous){
         var update=player(fighter,entry,now,cycle,null,hit==null);
         if(update==null) break;
         if(update!=snapshot[i]){
           snapshot=snapshot.clone();
           snapshot[i]=update;
         }
         fighter=null;
         return snapshot;
       }
     }
   }
   nextSample=now+SAMPLE_MS;
   var observed=actors.isEmpty() ? EMPTY : new Observation[actors.size()];
   int size=0;
   for(Actor actor : actors){
     if(distance(actor,position)>RANGE || actor.getWorldView()!=view) continue;
     var entry=identities.get(actor);
     if(actor instanceof NPC){
       boolean shared=actor==primary && pose!=null;
       int id=shared ? pose.id : resolvedNpcModel((NPC) actor);
       if(id<0) continue;
       var motion=shared ? pose.actor.coarse() : observe(actor,false,cycle);
       observed[size++]=new Observation(entry.key,id,null,motion,null,now);
     } else {
       var member=player((Player) actor,entry,now,cycle,local,false);
       if(member!=null) observed[size++]=member;
     }
   }
   fighter=null;
   return snapshot=size==observed.length ? observed : Arrays.copyOf(observed,size);
 }

 // A focused hit or projectile keeps the roster label and combat level.
 private Observation player(Player player,Entry entry,long now,int cycle,
     Player local,boolean barOnly){
   var previous=entry.previous;
   String label=previous==null ? null : previous.localLabel;
   CacheRequest.Look look=previous==null ? null : previous.look;
   ActorData pose;
   if(barOnly){
     pose=previous.actor;
     int bar=visibleBar(player);
     if(bar!=pose.playerBar) pose=pose.withBar(bar,0,-1);
     else if(previous.observedAt==now && previous.combatant!=null) return previous;
   } else {
     var composition=player.getPlayerComposition();
     if(composition==null) return null;
     look=reuseLook(composition,look);
     pose=observe(player,true,cycle);
   }
   boolean involved=true,fighting=player==fighter;
   int level;
   if(local==null) level=previous.combatLevel;
   else {
     if(label==null) label=ReplayNames.player(player.getName());
     level=player.getCombatLevel();
     boolean attacking=player.getInteracting()==local,targeted=local.getInteracting()==player;
     involved=attacking || targeted;
     if(attacking &&(pose.motion!=null ? pose.motion.action : player.getAnimation()>=0)
         || targeted && local.getAnimation()>=0)
       fighting|=player.getHealthRatio()>=0 || local.getHealthRatio()>=0;
     fighting&=label!=null;
   }
   if(fighting) markCombat(entry,now);
   if(!barOnly &&(involved || entry.recent(now))) pose.playerBar=visibleBar(player);
   return entry.previous=new Observation(entry.key,-1,look,pose,fighting ? label : null,now,label,level);
 }

 static CacheRequest.Look reuseLook(PlayerComposition composition,CacheRequest.Look previous){
   return previous!=null && previous.matches(composition) ? previous : CacheRequest.Look.from(composition);
 }

 static int visibleBar(Player player){
   int ratio=player.getHealthRatio();
   if(ratio<0) return -1;
   int scale=player.getHealthScale();
   if(scale<=0 || ratio>scale) return -1;
   return Math.max(ratio>0 ? 1 : 0,(int)(ratio*(long) ReplayPrecision.BAR_WIDTH/scale));
 }

 private static ActorData observe(Actor actor,boolean precise,int cycle){
   var pose=ActorData.from(actor,precise,actor.getWorldLocation(),actor.getWorldView());
   var effects=actor.getSpotAnims();
   if(effects==null) return pose;
   int count=0;
   for(ActorSpotAnim spot : effects){
     int id=spot.getId(),frame=spot.getFrame(),height=spot.getHeight();
     if(spot.getStartCycle()>cycle || id<0 || id>65535 || frame<0 || frame>65535
         || height< -4096 || height>4096) continue;
     if(pose.spots==null) pose.spots=new Spot[ReplayPrecision.MAX_SPOTS];
     pose.spots[count++]=new Spot(id,frame,height);
     if(count==pose.spots.length) return pose;
   }
   if(count>0) pose.spots=Arrays.copyOf(pose.spots,count);
   return pose;
 }

 // Keys are assigned only after both bounded selections are stable.
 private void elect(Player local,long now){
   actors.clear();
   if(view!=null){
     for(NPC npc : view.npcs()){
       int distance=distance(npc,center);
       if(distance<=RANGE) select(npc,npc==pinned ? -1 : distance,0,NPC_LIMIT);
     }
     int start=actors.size();
     Actor target=local.getInteracting();
     for(Player player : view.players()){
       if(player==local || player.getPlayerComposition()==null) continue;
       int distance=distance(player,center);
       if(distance>RANGE) continue;
       boolean involved=player==fighter || player==target || player.getInteracting()==local;
       select(player,player==fighter ? -1 : involved ? distance : RANGE+1+distance,start,PLAYER_LIMIT);
     }
   }
   generation++;
   for(Actor actor : actors) identify(actor).generation=generation;
   if(pinned!=null && view!=null && pinned.getWorldView()==view) identify(pinned).generation=generation;
   identities.values().removeIf(entry ->{
     if(entry.generation!=generation){
       entry.key=-1;
       entry.previous=null;
     }
     if(entry.fought!=NO_COMBAT && !entry.recent(now)){
       entry.fought=NO_COMBAT;
       combatCount--;
     }
     return entry.idle();
   });
 }

 private static int distance(Actor actor,WorldPoint center){
   return actor.getLocalLocation()==null ? Integer.MAX_VALUE : actor.getWorldLocation().distanceTo(center);
 }

 private void select(Actor actor,int priority,int start,int limit){
   int slot=ReplayArenaCapture.reserve(actors,priorities,start,start+limit,priority);
   if(slot>=0) actors.add(slot,actor);
 }

 static boolean zulrah(Actor actor){
   if(!(actor instanceof NPC)) return false;
   int id=((NPC) actor).getId();
   return id==NpcID.SNAKEBOSS_BOSS_RANGED || id==NpcID.SNAKEBOSS_BOSS_MAGIC
       || id==NpcID.SNAKEBOSS_BOSS_MELEE;
 }

 private static boolean matchesOrigin(Actor npc,Player local,WorldPoint from){
   if(!zulrah(npc) || npc.getWorldView()!=local.getWorldView()) return false;
   var area=npc.getWorldArea();
   return area!=null && area.contains(from);
 }

 private boolean zulrahAt(Player local,WorldPoint from){
   if(matchesOrigin(pinned,local,from) || matchesOrigin(local.getInteracting(),local,from)) return true;
   for(Actor actor : actors) if(matchesOrigin(actor,local,from)) return true;
   return false;
 }

 private static boolean spell(int id,int first,int last){
   return id>=first && id<=last &&(id-first)%3==0;
 }

 private static final int NONE=Integer.MIN_VALUE,FALLBACK_LIMIT=32,RETRY_LIMIT=4,MAX_CYCLES=5000/CYCLE;

 private static final class Flight{
   int recordedEnd=NONE;
   Player retry;
   int key,start,effect,seen,sampled,measuredEnd;
   boolean idle(){ return recordedEnd==NONE && retry==null && key==0; }
 }

 // The recorder and the POV path tracker share projectile identity and the same lock.
 final class Projectiles{
   private final IdentityHashMap<Projectile,Flight>entries=new IdentityHashMap<>();
   private int retryCount,measuredCount,nextPath,last=NONE,scanCycle=NONE,scanLimit;
   private final List<Projectile>scan=new ArrayList<>();
   private boolean available;
   private final int[] point=new int[8];

   synchronized int pending(){ return retryCount; }
   private boolean recorded(Projectile p){
     Flight e=entries.get(p);
     return e!=null && e.recordedEnd!=NONE;
   }
   private Flight entry(Projectile p){ return entries.computeIfAbsent(p,ignored -> new Flight()); }

   synchronized void reset(){
     entries.clear();
     retryCount=0;
     suspend();
   }

   synchronized void suspend(){
     entries.values().removeIf(e ->{ e.key=0; return e.idle(); });
     measuredCount=0;
     last=NONE;
     beginTick();
   }

   synchronized void retire(int cycle){
     entries.values().removeIf(e ->{
       if(e.recordedEnd<cycle) e.recordedEnd=NONE;
       return e.idle();
     });
   }

   synchronized void beginTick(){
     scanCycle=NONE;
     scan.clear();
   }

   private List<Projectile>scan(Client client,int cycle,int limit){
     if(scanCycle!=cycle || scanLimit<limit){
       var shots=client.getProjectiles();
       scanCycle=cycle;
       scanLimit=limit;
       scan.clear();
       available=shots!=null;
       if(available) for(Projectile p : shots){
         if(scan.size()==limit) break;
         scan.add(p);
       }
     }
     return available ? scan : null;
   }

   synchronized void fallback(Client client,Player player,boolean zulrah){
     int cycle=client.getGameCycle(),count=0;
     var shots=scan(client,cycle,FALLBACK_LIMIT);
     if(shots==null) return;
     Actor target=player.getInteracting();
     for(Projectile p : shots){
       if(++count>FALLBACK_LIMIT) break;
       if(p==null || recorded(p)) continue;
       var flight=new Launch(p);
       if(flight.end<=cycle) continue;
       Actor from=flight.source,to=flight.target;
       if(to==player || zulrah && flight.zulrah() || from==player
           || to==null && from instanceof NPC && key(from)>=0
           || target!=null && to==target && from==null) flight.capture(player,cycle);
     }
   }

   synchronized void retry(Player player,int cycle){
     if(retryCount==0) return;
     var ready=new ArrayList<Launch>(retryCount);
     for(var item : entries.entrySet()){
       Flight e=item.getValue();
       if(e.retry==null) continue;
       Projectile p=item.getKey();
       if(e.retry==player && e.recordedEnd==NONE && p.getEndCycle()>cycle){
         if(cycle<=p.getStartCycle()) continue;
         ready.add(new Launch(p));
       }
       e.retry=null;
       retryCount--;
     }
     entries.values().removeIf(Flight::idle);
     for(Launch flight : ready) flight.capture(player,cycle);
   }

   synchronized void moved(Projectile p,Player player,int cycle){
     if(!recorded(p)) new Launch(p).capture(player,cycle);
   }

   // A retry snapshots the launch before recording any of the ready shots.
   private final class Launch{
     final Projectile projectile;
     final int start,end,effect;
     Actor source;
     final Actor target;
     final WorldPoint from,to;

     Launch(Projectile projectile){
       this.projectile=projectile;
       start=projectile.getStartCycle();
       end=projectile.getEndCycle();
       effect=projectile.getId();
       source=projectile.getSourceActor();
       target=projectile.getTargetActor();
       from=projectile.getSourcePoint();
       to=projectile.getTargetPoint();
     }

     boolean startsAt(Actor actor){
       return from!=null &&(from.equals(actor.getWorldLocation()) || from.equals(renderedTile(actor)));
     }

     boolean zulrah(){
       return effect==SNAKEBOSS_ORB || effect==SNAKEBOSS_DOUBLE_ORB
           || effect==SNAKEBOSS_FIREBALL || effect==SNAKEBOSS_EGG;
     }

     Actor shooter(Player local){
       if(target==local){
         Actor shooter=null;
         for(Actor actor : actors) if(actor.getInteracting()==local && startsAt(actor)){
           if(shooter!=null || !(actor instanceof Player) || actor.getWorldView()!=local.getWorldView()) return null;
           shooter=actor;
         }
         return shooter;
       }
       if(target==null || target!=local.getInteracting()
           || target.getWorldView()!=local.getWorldView() || !startsAt(local)) return null;
       for(Actor actor : actors)
         if(actor!=target && actor.getInteracting()==target && startsAt(actor)) return null;
       return local;
     }

     ShotData primary(Player player,WorldPoint other,int delay,int duration){
       var pos=renderedTile(player);
       if(pos.distanceTo(other)>24 || duration==0) return null;
       return new ShotData(effect,other.getX()-pos.getX(),other.getY()-pos.getY(),
           delay,duration,source==player);
     }

     Shot crowdShot(Player local,Actor other,int delay,int duration){
       boolean boss=zulrah() &&(target==null || target==local);
       boolean involved=source==local || target==local || key(source)>=0 || key(target)>=0;
       if(!involved && !(boss &&(source==null || ReplayCrowdCapture.zulrah(source)))) return null;
       WorldPoint position=local.getWorldLocation(),from=this.from,to=this.to;
       if(from==null && source!=null) from=source.getWorldLocation();
       if(to==null && target!=null) to=target.getWorldLocation();
       if(from==null || to==null || from.distanceTo(position)>24 || to.distanceTo(position)>24) return null;
       if(source==local && target instanceof Player) from=renderedTile(local);
       if(duration==0 || effect<0 || effect>65535) return null;
       boolean npcShot=source instanceof NPC && key(source)>=0 && !(target instanceof Player && target!=local);
       if(boss && !npcShot)
         npcShot=source==null ? zulrahAt(local,from) : matchesOrigin(source,local,from);
       if(!involved && !npcShot) return null;
       String combatant=null;
       if(other instanceof Player){
         locate(local,position);
         focus((Player) other);
         combatant=((Player) other).getName();
       }
       int tracking=target==local ? Shot.LOCAL : target==null ? Shot.TILE
           : target==fighter ? identify(target).key : key(target);
       return new Shot(0,effect,delay,duration,from.getX(),from.getY(),to.getX(),to.getY(),
           combatant,npcShot,tracking);
     }

     void capture(Player player,int cycle){
       if(source==null) source=shooter(player);
       int wait=start-cycle,life=end-start;
       if(source==player && target==null && cycle<=start && wait<=MAX_CYCLES && end>start+1
           &&(spell(effect-1,WINDBOLT_CASTING,EARTHBLAST_CASTING)
               || spell(effect-1,FIREWAVE_CASTING,EARTHWAVE_CASTING))){
         Flight e=entries.get(projectile);
         if(retryCount<RETRY_LIMIT || e!=null && e.retry!=null){
           e=entry(projectile);
           if(e.retry==null) retryCount++;
           e.retry=player;
           return;
         }
       }
       int delay=wait*CYCLE;
       int duration=life>0 && life<=MAX_CYCLES && wait>=-MAX_CYCLES && wait<=MAX_CYCLES ? life*CYCLE : 0;
       Actor other=source==player ? target : target==player ? source : null;
       NPC npc=other instanceof NPC ?(NPC) other : null;
       var shot=npc==null ? null : primary(player,renderedTile(npc),delay,duration);
       Shot crowded=null;
       if(shot==null){
         crowded=crowdShot(player,other,delay,duration);
         if(crowded==null) return;
         if(source==null){
           if(crowded.npcShot && target==player) shot=primary(player,from,delay,duration);
           else if(!crowded.npcShot &&(zulrah() || target!=null && target!=player)) return;
         }
       }
       entry(projectile).recordedEnd=end;
       if(shot!=null) listener.record(shot,null,npc);
       else if(acceptShot(cycle)) listener.record(null,crowded,null);
     }
   }

   synchronized void tick(Client client,PovTrack.Buffer buffer,long t,Player player,LocalPoint pos,int floor){
     try{
       var view=player.getWorldView();
       if(view==null || !view.isTopLevel()){ suspend(); return; }
       int cycle=client.getGameCycle();
       observe(scan(client,cycle,MAX_ACTIVE),cycle,player.getWorldLocation().getPlane(),
           pos.getX(),pos.getY(),floor,t,buffer);
     } catch(RuntimeException unavailable){
       suspend();
     }
   }

   synchronized void observe(Iterable<Projectile>shots,int cycle,int plane,int x,int y,int floor,
       long t,PovTrack.Buffer buffer){
     if(cycle==last) return;
     if(cycle<last || shots==null) suspend();
     last=cycle;
     if(shots==null) return;
     entries.values().removeIf(e ->{
       if(e.key!=0 &&(cycle>e.measuredEnd || cycle-e.seen>2)){
         e.key=0;
         measuredCount--;
       }
       return e.idle();
     });
     int scanned=0;
     for(Projectile p : shots){
       if(++scanned>MAX_ACTIVE) break;
       if(p==null) continue;
       int start=p.getStartCycle(),duration=p.getEndCycle()-start,age=cycle-start;
       if(age<0 || age>duration || duration<1 || duration>MAX_CYCLES
           || p.getSourceLevel()!=plane || p.getTargetLevel()!=plane) continue;
       int effect=p.getId();
       Flight h=entries.get(p);
       if(h!=null && h.key!=0){
         if(h.start==start && h.effect==effect){
           h.measuredEnd=start+duration;
           h.seen=cycle;
           if(cycle-h.sampled<2 && age<duration-1) continue;
         } else {
           h.key=0;
           measuredCount--;
           if(h.idle()) entries.remove(p);
         }
       }
       double px=p.getX(),py=p.getY(),dz=floor-p.getZ();
       if(!Double.isFinite(px+py+dz) || px==0 && py==0 || abs(px-x)>PovProjectiles.RANGE
           || abs(py-y)>PovProjectiles.RANGE || abs(dz)>4096 || effect<0 || effect>65535) continue;
       if(h==null || h.key==0){
         if(measuredCount>=MAX_ACTIVE) continue;
         h=entry(p);
         h.key=nextPath=nextPath%65535+1;
         h.start=start;
         h.effect=effect;
         h.measuredEnd=start+duration;
         measuredCount++;
       }
       h.sampled=h.seen=cycle;
       point[KEY]=h.key;
       point[EFFECT]=effect;
       point[AGE]=age;
       point[LIFE]=duration;
       point[X]=(int) round(px-x);
       point[Y]=(int) round(py-y);
       point[Z]=(int) round(dz);
       point[YAW]=p.getOrientation()&2047;
       buffer.put(PovTrack.PROJECTILE,t,point);
     }
   }
 }
}
