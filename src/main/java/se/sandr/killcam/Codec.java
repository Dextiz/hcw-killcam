package se.sandr.killcam;

import static java.lang.Math.*;
import static se.sandr.killcam.ReplayClip.*;
import static se.sandr.killcam.Crowd.*;
import java.io.*;
import java.nio.ByteBuffer;
import static java.nio.charset.StandardCharsets.*;
import java.util.*;
import java.util.zip.*;
import se.sandr.killcam.CacheRequest.Look;
import se.sandr.killcam.KillCamRuntime.*;
import static se.sandr.killcam.Arena.*;
import se.sandr.killcam.ReplayClip.Frame;
import static se.sandr.killcam.Items.*;

final class Codec{
static final byte[] EMPTY=new byte[0];
static final int LEGACY_RELAY_LIMIT=8*1024,STANDARD_LIMIT=20*1024,LIMIT=80_000;
static final String BATTLE_HEADER="HCW-Battle-Max-Payload";
private static final int WINDOW=0x40; // 10 seconds before, 4 after
static boolean baseTrack(int tag){
 return between(tag,BASE,WITH_ITEMS)||between(tag,WINDOW|LONG,WINDOW|RICH);
}
static final int CROWD_LIMIT=32768,LOCAL_LIMIT=131072;
private static final int BASE=5,OVERHEADS=6,BANK=7,LONG=8,SCENES=9,CROWD=10,PK=11,
   LOCAL_MOTION=12,LOCAL_ARENA=13,LOCAL_OBJECTS=14,RICH=15,WITH_ITEMS=16;
private static final int MAX_ITEM_BYTES=2+(CAPACITY+WORN.length)*8,MAX_OBJECT_ID=(1<<24)-1;
private static final int MODEL=1,POSITION=2,YAW=4,SEQUENCE=8,FRAME=16;
private static final int ALL_FIELDS=MODEL|POSITION|YAW|SEQUENCE|FRAME;

static boolean eligibleForRelay(ReplayClip clip){
 return !clip.test&&!clip.unconfirmed &&(clip.kind==ReplayDetails.HCW?!clip.normalWorld :
     ReplayDetails.known(clip.kind) && clip.rich && clip.normalWorld && clip.pkVictim==null) &&(!clip.localMotion || clip.rich) && clip.duration==LENGTH
    &&clip.revision>0;
}

static Map<String,Integer>pvpFighters(ReplayClip clip){
 String opponent=clip.pkVictim==null?clip.killer:RecentDeaths.playerKey(clip.pkVictim);
 if(opponent==null||!clip.combatants.containsValue(opponent)) return Map.of();
 var fighters=new HashMap<String,Integer>();
 fighters.put(opponent,0);
 boolean seen=false;
 var frames=clip.crowd.frames;
 for(int i=frames.size()-1;i>=0;i--){
   var frame=frames.get(i);
   if(frame.time>clip.eventTime()) continue;
   for(var member:frame.members){
     if(member.model>=0) continue;
     String fighter=clip.combatants.get(member.key);
     if(fighter==null) continue;
     seen|=opponent.equals(fighter);
     if(fighters.size()<PLAYER_LIMIT) fighters.putIfAbsent(fighter,fighters.size());
   }
 }
 return seen?fighters:Map.of();
}

static boolean validRelayPayload(ReplayClip clip){ return validRelayPayload(clip,null);}

static boolean validRelayPayload(ReplayClip clip,BitSet players){
 if(!clip.names.empty() || !eligibleForRelay(clip) || clip.rich && !clip.publicTrack) return false;
 if(players!=null) players.clear();
 // Public player and NPC slots must stay disjoint across the entire clip.
 int firstNpc=Integer.MAX_VALUE,lastPlayer=-1;
 if(clip.rich) for(var frame:clip.frames){
   var primary=frame.state.npc;
   if(primary!=null&&primary.actorKey>=0) firstNpc=min(firstNpc,primary.actorKey);
 }
 for(var frame:clip.crowd.frames){
   var primary=clip.rich?clip.stateAt(frame.time).npc:null;
   int npcs=primary==null?0:1;
   for(var member:frame.members){
     if(member.model<0){
       lastPlayer=max(lastPlayer,member.key);
       if(players!=null) players.set(member.key);
     } else {
       if(++npcs>NPC_LIMIT || !clip.rich || primary!=null && primary.actorKey==member.key) return false;
       firstNpc=min(firstNpc,member.key);
     }
   }
 }
 if(!clip.rich) return clip.crowd.empty() || lastPlayer>=0 && lastPlayer<STANDARD_PER_TYPE;
 return lastPlayer<PLAYER_LIMIT&&firstNpc>=(lastPlayer<STANDARD_PER_TYPE?STANDARD_PER_TYPE:PLAYER_LIMIT);
}

static byte[] encodePrivate(ReplayClip clip) throws IOException{
 if(clip.publicTrack||clip.remote) return new Wire(clip).encode(LOCAL_LIMIT,null,false);
 var retained=new ReplayNames();
 var details=clip.rich?new ReplayDetails(clip):null;
 if(details!=null) details.targets(clip);
 int budget=LOCAL_LIMIT-(details==null?0:details.reserve());
 var local=retained.local(new Wire(clip).encode(budget,retained,false),budget);
 return details==null?local:details.encode(local,retained,LOCAL_LIMIT,true);
}

private static int version(ReplayClip clip){
 if(clip.rich) return RICH;
 if(!clip.arena.frames.isEmpty()) return clip.arena.frames.stream()
     .anyMatch(frame->!frame.snapshot.props.isEmpty())?LOCAL_OBJECTS:LOCAL_ARENA;
 if(clip.localMotion) return LOCAL_MOTION;
 if(clip.pkVictim!=null) return PK;
 if(!clip.crowd.empty()) return CROWD;
 if(clip.duration==LENGTH) return clip.normalWorld||!clip.transitions.isEmpty()?SCENES:LONG;
 return clip.bank!=null?BANK:clip.overheads.isEmpty()?BASE:OVERHEADS;
}

// Bind a saved sidecar to the exact replay bytes, excluding its own header.
static int checksum(byte[] replay,byte[] sidecar,int header){
 var crc=new CRC32();
 crc.update(replay);
 if(sidecar!=null) crc.update(sidecar,header,sidecar.length-header);
 return (int)crc.getValue();
}

static void putPair(ByteBuffer out,int first,int second){
 out.putShort((short)first).putShort((short)second);
}

static byte[] written(ByteBuffer out){
 return out.hasRemaining()?Arrays.copyOf(out.array(),out.position()):out.array();
}

// Raw DEFLATE is used by terrain and piles. Motion uses the zlib wrapper.
// One output allocation and one compressor for all attempts at a given block.
static final class Block extends Deflater implements AutoCloseable{
 final byte[] bytes;

 Block(boolean raw,int capacity){ this(BEST_SPEED,raw,new byte[capacity]);}

 Block(int level,boolean raw,byte[] output){
   super(level,raw);
   bytes=output;
 }

 int encode(ByteBuffer input,int prefix){
   reset();
   setInput(input.array(),0,input.position());
   finish();
   int n=prefix+deflate(bytes,prefix,bytes.length-prefix);
   return finished()?n:-1;
 }

 @Override public void close(){ end();}
}

static ReplayClip decode(byte[] wire) throws IOException{
 check(between(wire.length,2,LOCAL_LIMIT),"invalid event length");
 var in=ByteBuffer.wrap(wire);
 return wire[0]==ReplayDetails.PRIVATE||wire[0]==ReplayDetails.SHARED
    ?ReplayDetails.read(in):ReplayNames.read(in,null);
}

// Optional blocks occur once in a fixed order. They all read from the same bounded packet.
static void readEvents(ByteBuffer input,Precision columns,ReplayClip clip) throws IOException{
 int tag=input.get();
 if(tag==WITH_ITEMS){
   check(input.remaining()>=6,"missing item header");
   int size=ushort(input);
   check(between(size,2,MAX_ITEM_BYTES)&&size+2<=input.remaining(),"invalid item length");
   var items=new Wire(clip,take(input,size),RICH);
   var inventory=items.stacks(null,CAPACITY);
   var equipment=items.stacks(null,WORN.length);
   check(!items.in.hasRemaining() &&(inventory!=null || equipment!=null),"invalid item snapshot");
   clip.items=new Items(inventory,equipment);
   tag=input.get();
   check((tag&~WINDOW)==RICH,"invalid item header");
 }
 check(baseTrack(tag),"invalid event version");
 int version=tag&~WINDOW;
 check(input.remaining()<wireLimit(version),"invalid event length for this version");
 var events=new Wire(clip,inflate(input,rawLimit(version),true),version);
 clip.tenFour=(tag&WINDOW)!=0;
 events.columns=columns;
 events.transfer(null,false);
 if(columns!=null) columns.finish(clip);
 check(!events.in.hasRemaining(),"trailing event data");
}

// Consume a length-delimited section without copying or exposing subsequent fields.
static ByteBuffer take(ByteBuffer in,int length){
 var part=in.slice().limit(length);
 in.position(in.position()+length);
 return part;
}

static String ascii(ByteBuffer in,int length){
 var value=new String(in.array(),in.arrayOffset()+in.position(),length,US_ASCII);
 in.position(in.position()+length);
 return value;
}

static ByteBuffer inflate(ByteBuffer packed,int max,boolean raw) throws IOException{
 return inflate(packed,max,raw,max(1024L,2L*packed.remaining()));
}

static ByteBuffer inflate(ByteBuffer packed,int max,boolean raw,long initial) throws IOException{
 check(max>=0&&max<Integer.MAX_VALUE,"invalid expansion limit");
 String error="invalid compressed events";
 int limit=max+1;
 var result=new byte[(int)min(limit,initial)];
 var inflater=new Inflater(raw);
 try{
   inflater.setInput(packed);
   int size=0;
   while(!inflater.finished()){
     if(size==result.length){
       check(result.length<limit,error);
       result=Arrays.copyOf(result,(int)min(limit,2L*result.length));
     }
     int added=inflater.inflate(result,size,result.length-size);
     size+=added;
     check(size<=max &&(added!=0 || inflater.finished()),error);
   }
   check(inflater.getRemaining()==0,error);
   return ByteBuffer.wrap(result,0,size);
 } catch(DataFormatException e){
   throw new IOException(error,e);
 } finally{
   inflater.end();
 }
}

static int ushort(ByteBuffer in){ return in.getShort()&65535;}
static int ubyte(ByteBuffer in){ return in.get()&255;}
private static int nextByte(ByteBuffer in){ return in.hasRemaining()?ubyte(in):-1;}

static long readUnsigned(ByteBuffer source,int bits) throws IOException{
 long result=0;
 for(int shift=0;shift<bits;shift+=7){
   int b=nextByte(source);
   check(b>=0 &&(bits-shift>7 || b<(1<<(bits-shift))),"event integer overflow or truncation");
   result|=(long)(b&127)<<shift;
   if((b&128)==0) return result;
 }
 throw new IOException("event integer overflow");
}

static void writeUnsigned(OutputStream out,long value) throws IOException{
 while(value>=128){
   out.write((int)value|128);
   value >>>= 7;
 }
 out.write((int)value);
}

private static int wireLimit(int version){
 return version>=LOCAL_ARENA?LOCAL_LIMIT:version>=CROWD?CROWD_LIMIT:STANDARD_LIMIT;
}

private static int rawLimit(int version){
 return version>=LOCAL_ARENA?524288:version>=CROWD?262144:65536;
}

// The uncompressed extension can also be constructed outside Wire. Run
// the same roster checks there as when reading or writing an event stream.
static void validateCrowd(ReplayClip clip) throws IOException{
 var crowd=clip.crowd;
 check((crowd.empty() || clip.duration==LENGTH) && crowd.frames.size()<=MAX_SNAPSHOTS
    &&crowd.shots.size()<=MAX_SHOTS,"invalid crowd size");
 var identities=new BitSet();
 int previous=-1;
 for(var frame:crowd.frames){
   check(frame.time>previous&&frame.time<=clip.duration,"invalid crowd time");
   previous=frame.time; identities.clear();
   int players=0;
   for(var member:frame.members){
     int key=member.key;
     check(between(key,0,65535)&&!identities.get(key),"invalid crowd identity");
     identities.set(key);
     check(member.model>=0?member.model<=65535:~member.model<clip.looks.size(),"invalid crowd model");
     if(member.model<0) players++;
     validateActor(member.actor);
   }
   check(players<=PLAYER_LIMIT&&frame.members.length-players<=NPC_LIMIT,"invalid crowd size");
 }

 validateShots(crowd,clip.duration);
}

static void validateShots(Crowd crowd,int duration) throws IOException{
 int last=0;
 for(var shot:crowd.shots){
   check(between(shot.time,last,duration)&&between(shot.effect,0,65535)
      &&between(shot.delay,-5000,5000)&&between(shot.duration,1,5000)
      &&inside(shot.fromX,shot.fromY,16384)&&inside(shot.toX,shot.toY,16384),"invalid crowd projectile");
   last=shot.time;
 }
}

static boolean between(long n,long min,long max){ return n>=min&&n<=max;}
static boolean inside(int x,int y,int size){ return x>=0&&x<size&&y>=0&&y<size;}

private static void validateActor(ActorData actor) throws IOException{
 check(inside(actor.x,actor.y,16384)&&between(actor.yaw,0,2047),"actor outside map");
 var m=actor.motion;
 check(m==null || inside(m.x,m.y,128) && validAnimation(m.movement,m.frame),
     "invalid local motion sample");
}

private static boolean validAnimation(int sequence,int frame){
 return between(sequence,-1,65535)&&between(frame,0,65535);
}

static void check(boolean valid,String explanation) throws IOException{
 if(!valid) throw new IOException(explanation);
}

static final class Wire extends ByteArrayOutputStream{
 final ReplayClip clip;
 final int version;
 final ByteBuffer in;
 final boolean reading;
 final WriteScratch scratch;
 Precision columns;
 BitSet pendingHits;
 boolean marked;
 int impactLimit=MAX_IMPACTS;

 Wire(ReplayClip clip){ this(clip,null,version(clip));}

 private Wire(ReplayClip clip,ByteBuffer in,int version){
   super(in==null?2048:0);
   this.clip=clip; this.version=version;
   this.in=in;
   reading=in!=null;
   scratch=reading?null:new WriteScratch();
 }

 byte[] encode(int budget,ReplayNames retained,boolean overflow) throws IOException{
   reset();
   marked=false;
   if(pendingHits!=null) pendingHits.clear();
   transfer(retained,overflow);
   int body=size();
   var items=clip.items;
   if(items!=null){
     check(clip.rich &&(items.inventory!=null || items.equipment!=null),"invalid item snapshot");
     stacks(items.inventory,CAPACITY);
     stacks(items.equipment,WORN.length);
   }
   byte[] data=body<=rawLimit(version)?packet(body,budget):null;
   if(data!=null) return data;
   check(impactLimit>LEGACY_IMPACTS&&clip.arena.extended(),"replay exceeds encoded size limit");
   impactLimit=LEGACY_IMPACTS;
   return encode(budget,retained,overflow);
 }

 private byte[] packet(int body,int budget) throws IOException{
   int limit=min(budget,wireLimit(version));
   check(limit>1,"replay exceeds encoded size limit");
   int items=count-body,available=items==0?limit:limit-items-3;
   var packed=new byte[min(limit,body+256)+1];
   int size=pack(body,packed,Deflater.DEFAULT_COMPRESSION);
   if(size<0) size=pack(body,packed,Deflater.BEST_COMPRESSION);
   else if(size>available&&available>1){
     var smaller=new byte[available+1];
     int reduced=pack(body,smaller,Deflater.BEST_COMPRESSION);
     if(reduced>0){
       size=reduced; packed=smaller;
     }
   }
   if(size<=0 || size>available && !clip.publicTrack) return null;
   packed[0]=(byte)(version|(clip.tenFour?WINDOW:0));
   if(items==0||size>available) return Arrays.copyOf(packed,size);
   return ByteBuffer.allocate(3+items+size).put((byte)WITH_ITEMS).putShort((short)items)
       .put(buf,body,items).put(packed,0,size).array();
 }

 private int pack(int length,byte[] wire,int level){
   try(var zip=new Block(level,true,wire)){
     int n=zip.encode(ByteBuffer.wrap(buf).position(length),1);
     return n<wire.length?n:-1;
   }
 }

 private static final class WriteScratch{
   final Look look=new Look();
   final ActorData actor=new ActorData();
   final NpcData npc=new NpcData();
   final ShotData shot=new ShotData();
   final State state=new State();
 }

 int b(int value) throws IOException{ return b(value,255);}

 int b(int value,int max) throws IOException{
   if(reading) value=nextByte(in);
   check(between(value,0,max),"event byte outside range");
   if(!reading) write(value);
   return value;
 }

 long bounded(long value,long max) throws IOException{
   if(reading) value=readUnsigned(in,63);
   check(between(value,0,max),"event field outside range");
   if(!reading) writeUnsigned(this,value);
   return value;
 }

 int u(int value,int max) throws IOException{ return (int)bounded(value,max);}

 int s(int value,long max) throws IOException{
   long n=bounded(((long)value<<1)^(value>>31),max);
   return (int)((n>>>1)^-(n&1));
 }

 boolean f(boolean value) throws IOException{ return b(value?1:0,1)!=0;}

 String text(String value) throws IOException{
   if(!reading){
     var bytes=value.getBytes(UTF_8);
     u(bytes.length,160);
     write(bytes);
     return value;
   }
   int size=u(0,160);
   check(in.remaining()>=size,"truncated player name");
   return UTF_8.newDecoder().decode(take(in,size)).toString();
 }

 int u16(int value) throws IOException{ return u(value,65535);}
 int s16(int value) throws IOException{ return s(value,65535);}
 int optional(int value) throws IOException{ return u(value+1,65536)-1;}
 int coordinate(int value) throws IOException{ return u(value,(16384<<7)-1);}

 private static final Location EMPTY_LOCATION=new Location(0,0,0,0,null);

 Location location(Location source,int time,boolean origin) throws IOException{
   if(reading) source=EMPTY_LOCATION;
   int plane=origin?b(source.plane,3):0,x=s16(source.x),y=s16(source.y);
   if(!origin) plane=b(source.plane,3);
   check(inside(x,y,16384),"invalid replay location");
   var chunks=f(source.chunks!=null)?numbers(source.chunks,25,true,value->s(value,0xffffffffL)):null;
   return reading?new Location(time,plane,x,y,chunks):source;
 }

 int[][] icons(int[][] source,int max) throws IOException{
   int count=u(source==null?0:source.length,max);
   if(reading) source=new int[count][2];
   for(int[] icon:source){
     int id=u16(icon[0]),sprite=u(icon[1],255);
     if(reading){ icon[0]=id; icon[1]=sprite;}
   }
   return source;
 }

 private void transfer(ReplayNames retained,boolean overflow) throws IOException{
   boolean local=version>=LOCAL_MOTION;
   if(reading){
     clip.localMotion=local; clip.rich=version==RICH;
   }
   boolean rich=clip.rich,tenFour=clip.tenFour;
   String name=text(clip.name);
   int start=rich?u(clip.firstTime,clip.eventTime()):0;
   boolean publicTrack=rich&&f(clip.publicTrack);
   String victim=version==PK || rich && f(clip.pkVictim!=null)?text(clip.pkVictim):null;
   boolean test=f(clip.test);
   int revision=u16(clip.revision);
   Location origin=location(clip.origin,0,true);
   int duration=version<LONG?7000:LENGTH;
   if(reading){
     clip.duration=duration;
     clip.name=name; clip.firstTime=start; clip.publicTrack=publicTrack;
     clip.pkVictim=victim; clip.test=test; clip.revision=revision; clip.origin=origin;
   }
   check(clip.duration==duration &&(!tenFour || version>=LONG)
       && clip.localMotion==local &&(!local || rich || clip.pkVictim==null),"invalid replay window");
   int maxFrames=version<LONG?240:MAX_FRAMES;
   timed(clip.looks,version>=CROWD?MAX_LOOKS:LEGACY_LOOKS,false,false,null,this::look);
   timed(clip.frames,maxFrames,false,false,
       (frame,time)->{
         int look=b(reading?0:frame.look,clip.looks.size()-1);
         State pose=state(reading?null:frame.state);
         if(time==clip.eventTime() &&(test || victim!=null || pose.hp==0)) marked=true;
         if(pose.hitTarget!=-1){
           check(tenFour&&pose.hit!=null&&!hitsNpc(pose.hit)&&pose.hitTarget>=0,"invalid player hit");
           if(pendingHits==null) pendingHits=new BitSet();
           pendingHits.set(pose.hitTarget);
         }
         return reading?new Frame(time,look,pose):frame;
       });
   check(marked&&clip.frames.get(0).time==start,"invalid start or missing replay event");
   if(version>=OVERHEADS) timed(clip.overheads,maxFrames,false,true,(frame,time)->{
     var data=reading?new OverheadData():frame.icons;
     var player=icons(data.player,2);
     var npc=icons(data.npc,8);
     boolean bar=f(data.player_bar);
     if(!reading) return frame;
     data.player=player; data.npc=npc;
     data.player_bar=bar;
     return new Overheads(time,data);
   });
   if(version==BANK || version>=LONG && f(clip.bank!=null)){
     long gp=bounded(clip.bank==null?0:clip.bank.gp,Long.MAX_VALUE);
     boolean partial=f(clip.bank!=null&&clip.bank.partial);
     if(reading) clip.bank=new LocalBankValue.Report(gp,partial);
   }
   if(version>=SCENES){
     boolean normalWorld=f(clip.normalWorld);
     if(reading) clip.normalWorld=normalWorld;
     timed(clip.transitions,MAX_CHANGES,false,true,(map,time)->location(map,time,false));
   }
   check(version>=LONG || !clip.normalWorld && clip.transitions.isEmpty(),"invalid scene changes");
   check(victim==null || (eligibleForRelay(clip) || rich && clip.normalWorld && !publicTrack && !test)
      &&clip.bank==null&&ReplayNames.valid(victim)
      &&!victim.isBlank()&&!victim.replace('_',' ').strip().equalsIgnoreCase(name.replace('_',' ').strip()),
       "invalid PK subject");
   for(var scene:clip.transitions)
     check(scene.time>clip.eventTime()&&clip.frames.stream().anyMatch(f->f.time==scene.time&&f.state.visible),
         "invalid scene change time");
   if(version>=CROWD) crowd(retained,overflow);
   check(rich||!clip.crowd.empty()||clip.looks.size()<=LEGACY_LOOKS,"invalid outfit count");
   check(pendingHits==null||pendingHits.isEmpty(),"missing player");
   if(version>=LOCAL_ARENA){
     previousScene=Snapshot.EMPTY;
     timed(clip.arena.frames,MAX_FRAMES,false,true,this::arena);
   }
 }

 int[] stacks(int[] source,int size) throws IOException{
   if(!f(source!=null)) return null;
   if(reading) source=new int[2*size];
   check(source.length==2*size,"invalid container length");
   for(int i=0;i<source.length;i+=2){
     int id=source[i],quantity=source[i+1];
     check(quantity==0?id==0:quantity>0&&between(id,0,MAX_ID),"invalid item stack");
     id=u16(quantity==0?0:id+1)-1;
     if(id<0) continue;
     quantity=u(quantity,Integer.MAX_VALUE);
     check(quantity>0,"empty item stack");
     if(reading){
       source[i]=id;
       source[i+1]=quantity;
     }
   }
   return source;
 }

 interface NumberField{ int transfer(int value) throws IOException;}

 int[] numbers(int[] source,int maxCount,boolean exact,NumberField field) throws IOException{
   int count=u(source==null?0:source.length,maxCount);
   check(!exact||count==maxCount,"invalid instance chunk count");
   if(reading) source=new int[count];
   for(int i=0;i<count;i++){
     int value=field.transfer(source[i]);
     if(reading) source[i]=value;
   }
   return source;
 }

 short[][] overrides(short[][] source) throws IOException{
   int count=u(source==null?0:source.length,32);
   if(reading) source=new short[count][];
   for(int i=0;i<count;i++){
     var row=source[i];
     if(!f(row!=null)) continue;
     int length=u(row==null?0:row.length,256);
     if(reading) source[i]=row=new short[length];
     for(int j=0;j<length;j++){
       short v=(short)s16(row[j]);
       if(reading) row[j]=v;
     }
   }
   return source;
 }

 Look look(Look source,int ignored) throws IOException{
   var out=reading?new Look():scratch.look;
   if(reading) source=out;
   out.gender=b(source.gender);
   out.morph=s(source.morph,0xffffffffL);
   out.slots=numbers(source.slots,32,false,this::u16);
   out.colors=numbers(source.colors,32,false,this::b);
   out.dyes=overrides(source.dyes);
   out.textures=overrides(source.textures);
   check(out.dyes.length==out.slots.length&&out.textures.length==out.slots.length,"invalid outfit dimensions");
   return out;
 }

 private static final ActorData INITIAL=new ActorData();

 // Primary poses and first appearances use the same absolute fields.
 // Later rows inherit values, never the mutable actor from an earlier tick.
 ActorData actor(ActorData source,ActorData previous,int fields) throws IOException{
   var out=reading?new ActorData():scratch.actor;
   if(reading) source=out;
   var old=previous==null?INITIAL:previous;
   out.x=old.x+((fields&POSITION)!=0?s16(source.x-old.x):0);
   out.y=old.y+((fields&POSITION)!=0?s16(source.y-old.y):0);
   out.yaw=previous==null?u(source.yaw,2047)
       :(old.yaw+((fields&YAW)!=0?s16(((source.yaw-old.yaw+1024)&2047)-1024):0))&2047;
   out.seq=(fields&SEQUENCE)!=0?s16(source.seq):old.seq;
   out.frame=(fields&FRAME)!=0?u16(source.frame):old.frame;
   return out;
 }

 private static final MotionData EMPTY_MOTION=new MotionData(0,0,-1,0,false);

 MotionData motion(MotionData m) throws IOException{
   if(!f(m!=null)) return null;
   if(reading) m=EMPTY_MOTION;
   int x=b(m.x,127),y=b(m.y,127),movement=optional(m.movement),frame=movement>=0?u16(m.frame):0;
   boolean action=f(m.action);
   return reading?new MotionData(x,y,movement,frame,action):null;
 }

 NpcData npc(NpcData source) throws IOException{
   if(!f(source!=null)) return null;
   var out=reading?new NpcData():scratch.npc;
   if(reading) source=out;
   out.id=u16(source.id);
   out.actor=actor(source.actor,null,ALL_FIELDS);
   out.hp=s16(source.hp); out.scale=s16(source.scale);
   return out;
 }

 ShotData shot(ShotData source) throws IOException{
   if(!f(source!=null)) return null;
   var out=reading?new ShotData():scratch.shot;
   if(reading) source=out;
   out.id=s16(source.id); out.outgoing=f(source.outgoing);
   out.dx=s16(source.dx); out.dy=s16(source.dy);
   out.delay=s16(source.delay);
   out.duration=u(source.duration,5000);
   return out;
 }

 State state(State source) throws IOException{
   var out=reading?new State():scratch.state;
   if(reading) source=out;
   out.actor=actor(source.actor,null,ALL_FIELDS);
   out.npc=npc(source.npc);
   if(reading) out.camera=clip.rich?standardCamera():new int[]{u(0,2047),u(0,2047),u(0,8192)};
   var camera=source.camera;
   check(camera!=null&&camera.length==3&&inside(camera[0],camera[1],2048)
      &&between(camera[2],500,8192),"invalid camera");
   if(!reading&&!clip.rich) for(int angle:camera) writeUnsigned(this,angle);
   out.hp=u16(source.hp); out.max_hp=u16(source.max_hp);
   if(f(source.hit!=null)){
     int x=s16(reading?0:source.hit[0]),y=s16(reading?0:source.hit[1]);
     if(reading) out.hit=new int[]{x,y};
     if(clip.tenFour) out.hitTarget=optional(source.hitTarget);
   }
   out.shot=shot(source.shot); out.visible=f(source.visible);
   if(clip.localMotion){
     out.actor.motion=motion(source.actor.motion);
     if(out.npc!=null){
       var npc=source.npc;
       out.npc.actor.motion=motion(npc.actor.motion);
       out.npc.index=optional(npc.index);
       out.npc.actorKey=optional(npc.actorKey);
     }
   }
   validateActor(source.actor);
   var npc=source.npc;
   if(npc!=null){
     validateActor(npc.actor);
     check(clip.localMotion || between(npc.index,-1,65535) && between(npc.actorKey,-1,65535),"invalid local NPC identity");
   }
   check(source.shot==null||source.shot.duration>0,"invalid projectile duration");
   return source;
 }

 private static final Shot EMPTY_SHOT=new Shot(0,0,0,0,0,0,0,0,null);

 private Member[] previousRoster;
 private Map<Integer,Integer>keys;

 void crowd(ReplayNames retained,boolean overflow) throws IOException{
   previousRoster=null;
   if(!reading&&!clip.rich) keys=new HashMap<>();
   var crowd=clip.crowd;
   timed(crowd.frames,MAX_SNAPSHOTS,true,true,(frame,time)->roster(frame,time,retained));
   List<Shot>shots=crowd.shots;
   // A projected overflow has already been checked as a whole in ReplayDetails.
   boolean extended=overflow&&shots.size()>LEGACY_SHOTS;
   if(extended) shots=shots.subList(0,LEGACY_SHOTS);
   timed(shots,clip.rich&&!clip.publicTrack?MAX_SHOTS:LEGACY_SHOTS,true,false,
       shot->shot.time,(shot,time)->{
         if(reading) shot=EMPTY_SHOT;
         int effect=u16(shot.effect),delay=s16(shot.delay),duration=u(shot.duration,5000);
         int x=u(shot.fromX,16383),y=u(shot.fromY,16383);
         int toX=u(shot.toX,16383),toY=u(shot.toY,16383);
         return reading?new Shot(time,effect,delay,duration,x,y,toX,toY,null):shot;
       });
   if(!extended) validateCrowd(clip);
 }

 private Crowd.Frame roster(Crowd.Frame frame,int time,ReplayNames retained) throws IOException{
   int size=u(reading?0:frame.members.length,ACTOR_LIMIT);
   Member[] members=reading?new Member[size]:frame.members;
   for(int index=0;index<size;index++){
     Member member=members[index];
     int field=reading?u(0,2097151):0;
     int key=reading?field>>>5:clip.rich?member.key:keys.computeIfAbsent(member.key,ignored->keys.size());
     Member old=previousPose(reading?key:member.key,index);
     if(!reading){
       if(retained!=null&&member.model<0&&old==null)
         retained.remember(key,clip.names.get(member.key),clip.names.combat(member.key));
       field=u(key<<5|deltaFields(member,old),2097151);
     }
     int fields=field&ALL_FIELDS;
     check(old!=null||fields==ALL_FIELDS,"invalid first crowd pose");
     int model=(fields&MODEL)!=0?s(reading?0:member.model,131071):old.model;
     var actor=actor(reading?null:member.actor,old==null?null:old.actor,fields);
     var pose=reading?new Member(key,model,actor):member;
     if(columns!=null) columns.apply(pose);
     if(reading) members[index]=pose;
     if(pendingHits!=null&&pose.model<0&&pose.key>=0) pendingHits.clear(pose.key);
   }
   previousRoster=members;
   return reading?new Crowd.Frame(time,members):frame;
 }

 private Member previousPose(int key,int index){
   if(previousRoster==null) return null;
   if(index<previousRoster.length&&previousRoster[index].key==key) return previousRoster[index];
   for(Member member:previousRoster) if(member.key==key) return member;
   return null;
 }

 private static int deltaFields(Member member,Member previous){
   if(member==previous) return 0;
   if(previous==null) return ALL_FIELDS;
   var actor=member.actor;
   var old=previous.actor;
   return (member.model!=previous.model?MODEL:0)
       |(actor.x!=old.x||actor.y!=old.y?POSITION:0)
       |(actor.yaw!=old.yaw?YAW:0)|(actor.seq!=old.seq?SEQUENCE:0)
       |(actor.frame!=old.frame?FRAME:0);
 }

 <T>List<T>rows(List<T>source,int max,TimedRow<T>row) throws IOException{
   List<T>result=reading?new ArrayList<>():source;
   timed(result,max,false,false,null,row);
   return reading?List.copyOf(result):result;
 }

 interface TimedRow<T>{ T transfer(T source,int time) throws IOException;}

 <T>void timed(Track<T>target,int max,boolean delta,boolean strict,TimedRow<T>row) throws IOException{
   timed(target,max,delta,strict,target.timestamp,row);
 }

 <T>void timed(List<T>target,int max,boolean delta,boolean strict,
     java.util.function.ToIntFunction<T>timestamp,TimedRow<T>row) throws IOException{
   int count=u(target.size(),max),previous=0;
   if(reading&&target instanceof ArrayList)((ArrayList<?>)target).ensureCapacity(count);
   for(int i=0;i<count;i++){
     T source=reading?null:target.get(i);
     if(timestamp!=null){
       int base=delta?previous:0;
       int time=base+u(reading?0:timestamp.applyAsInt(source)-base,clip.duration-base);
       check(time>=previous &&(!strict || i==0 || time>previous),"invalid timeline order");
       previous=time;
     }
     T value=row.transfer(source,previous);
     if(reading) target.add(value);
   }
 }

 private static final Floor EMPTY_FLOOR=new Floor(0,0,0,0,0);
 private static final Tornado EMPTY_TORNADO=new Tornado(0,0,0,0,0,-1,0);
 private static final Impact EMPTY_IMPACT=new Impact(0,0,0,0,0);
 private static final Prop EMPTY_PROP=Prop.absent(new PropKey(0,0,0,0));

 Floor floor(Floor v,int ignored) throws IOException{
   if(reading) v=EMPTY_FLOOR;
   int x=u(v.x,16383),y=u(v.y,16383),id=u16(v.id),type=b(v.type,31),yaw=u(v.yaw,2047);
   check(dangerFloor(id),"invalid arena tile");
   return reading?new Floor(x,y,id,type,yaw):v;
 }

 Tornado tornado(Tornado v,int ignored) throws IOException{
   if(reading) v=EMPTY_TORNADO;
   int index=u16(v.index),id=u16(v.id),x=coordinate(v.x),y=coordinate(v.y);
   int yaw=u(v.yaw,2047),seq=optional(v.sequence),frame=u16(v.frame);
   check(Arena.tornado(id),"invalid tornado");
   return reading?new Tornado(index,id,x,y,yaw,seq,frame):v;
 }

 Impact impact(Impact v,int ignored) throws IOException{
   if(reading) v=EMPTY_IMPACT;
   int id=u16(v.id),x=coordinate(v.x),y=coordinate(v.y),height=s(v.height,8192),frame=u16(v.frame);
   return reading?new Impact(id,x,y,height,frame):v;
 }

 Prop prop(Prop source) throws IOException{
   if(reading) source=EMPTY_PROP;
   var key=source.key;
   int kx=u(key.x,16383),ky=u(key.y,16383),id=u(key.id,MAX_OBJECT_ID),type=b(key.type,31);
   if(reading) key=new PropKey(kx,ky,id,type);
   int model=u(source.model+1,MAX_OBJECT_ID+1)-1;
   if(model<0){
     check(inside(source.x,source.y,16384<<7)&&between(source.height,-16384,16383)
        &&between(source.yaw,0,2047)&&validAnimation(source.sequence,source.frame),"invalid absent object");
     return reading?Prop.absent(key):source;
   }
   int x=coordinate(source.x),y=coordinate(source.y),height=s(source.height,32767);
   int yaw=u(source.yaw,2047),sequence=optional(source.sequence),frame=u16(source.frame);
   return reading?new Prop(key,model,x,y,height,yaw,sequence,frame):source;
 }

 private Snapshot previousScene;

 private Arena.Frame arena(Arena.Frame frame,int time) throws IOException{
   var scene=reading?Snapshot.EMPTY:frame.snapshot;
   var floor=previousScene.floor;
   if(f(!scene.floor.equals(floor))) floor=rows(scene.floor,MAX_FLOORS,this::floor);
   var storms=rows(scene.storms,MAX_TORNADOES,this::tornado);
   var hits=scene.impacts;
   var impacts=rows(hits.size()>impactLimit?hits.subList(0,impactLimit):hits,impactLimit,this::impact);
   var previous=previousScene.props;
   var props=previous;
   if(version>=LOCAL_OBJECTS&&f(!scene.props.equals(previous))){
     props=rows(scene.props,MAX_PROPS,(value,ignored)->{
       int reuse=u(reading?0:previous.indexOf(value)+1,previous.size());
       return reuse==0?prop(value):previous.get(reuse-1);
     });
   }
   previousScene=reading?new Snapshot(floor,storms,impacts,props):scene;
   return reading?new Arena.Frame(time,previousScene):frame;
 }
}
}
