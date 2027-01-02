package se.sandr.killcam;

import static se.sandr.killcam.Timeline.*;
import static se.sandr.killcam.Codec.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;

@lombok.RequiredArgsConstructor(access=lombok.AccessLevel.PRIVATE)
final class RealViewPacket{
static final String HEADER="HCW-Real-View",SCENE_HEADER="HCW-Scene",INDEX_HEADER="HCW-Scene-Index";
static final int PREFIX=16;
private static final int MAGIC=0x48435232,SCENE_MAGIC=0x48435233,SCENE_PREFIX=24;
static final int MAX_PACKET=SCENE_PREFIX+LOCAL_LIMIT+MAX_FILE+SavedInstances.LIMIT;
final byte[] base,companion,scene;
private final ReplayClip expanded;

private RealViewPacket(byte[] base,byte[] companion){ this(base,companion,null,null);}

static byte[] encodeScene(ReplayClip source,Map<String,Integer>slots,boolean extended) throws IOException{
 byte[] base=source.project(slots,extended?ReplayClip.Format.FULL:ReplayClip.Format.SCENE);
 var scene=SavedInstances.encodeShared(source,base);
 byte[] view=publicView(base,source.pov,MAX_FILE);
 return extended||scene!=null||base.length+(view==null?0:PREFIX+view.length)>LIMIT
    ?packet(base,view,scene,true):null;
}

static byte[] join(byte[] base,byte[] view){ return view==null?base:packet(base,view,null,false);}

private static byte[] packet(byte[] base,byte[] view,byte[] scene,boolean wide){
 if(view==null) view=EMPTY;
 if(scene==null) scene=EMPTY;
 var out=ByteBuffer.allocate((wide?SCENE_PREFIX:PREFIX)+base.length+view.length+scene.length);
 out.putInt(wide?SCENE_MAGIC:MAGIC).putInt(base.length);
 if(wide) out.putInt(view.length);
 out.putInt(crc(base)).putInt(crc(view));
 if(wide) out.putInt(crc(scene));
 return out.put(base).put(view).put(scene).array();
}

private static int tag(byte[] wire){
 return wire==null||wire.length<4?0:ByteBuffer.wrap(wire).getInt();
}

static boolean expanded(byte[] bytes){ return tag(bytes)==SCENE_MAGIC;}

static boolean hasCamera(byte[] wire){
 if(wire.length<PREFIX) return false;
 var in=ByteBuffer.wrap(wire);
 return in.getInt(0)==MAGIC || in.getInt(0)==SCENE_MAGIC && wire.length>=SCENE_PREFIX && in.getInt(8)>0;
}

private static byte[] part(ByteBuffer in,int n,int checksum,boolean strict) throws IOException{
 if(n==0&&checksum==0) return null;
 var bytes=new byte[n];
 in.get(bytes);
 if(crc(bytes)==checksum) return bytes;
 check(!strict,"Damaged replay component");
 return null;
}

private static RealViewPacket unpack(byte[] packet,boolean incoming,int mode) throws IOException{
 boolean direct=mode!=0;
 int type=tag(packet);
 boolean extended=type==SCENE_MAGIC,strict=extended&&!incoming;
 check(!direct||extended,"Missing private replay layers");
 check(packet!=null&&between(packet.length,2,extended?MAX_PACKET:LIMIT),
     "Bad replay length");
 if(!extended&&type!=MAGIC) return new RealViewPacket(packet,null);
 check(packet.length>=(extended?SCENE_PREFIX:PREFIX),"Incomplete replay header");
 var in=ByteBuffer.wrap(packet).position(4);
 int b=in.getInt(),v=extended?in.getInt():packet.length-PREFIX-b;
 int bc=in.getInt(),vc=in.getInt(),sc=extended?in.getInt():0;
 check(between(b,2,LOCAL_LIMIT)&&between(v,0,MAX_FILE)&&b+v<=in.remaining()
    &&in.remaining()-b-v<=SavedInstances.LIMIT,"Invalid replay lengths");
 byte[] base=part(in,b,bc,true);
 if(!extended&&incoming&&!ReplayDetails.week(base)) return new RealViewPacket(base,null);
 byte[] view=part(in,v,vc,strict);
 if(!extended) return new RealViewPacket(base,camera(base,view,false));
 byte[] scene=part(in,in.remaining(),sc,strict);
 if(direct){
   var clip=decode(base);
   boolean segment=clip.rich&&!clip.publicTrack&&clip.pkVictim==null&&clip.tenFour
      &&(mode==4?!clip.test&&!clip.unconfirmed:clip.test);
   check((mode==1?privateClip(clip):segment) && (mode==2 || clip.bank==null)
       && (scene==null || SavedInstances.restore(clip,base,scene)),
       "Invalid private replay");
   return new RealViewPacket(base,mode==2?view:camera(base,view,true),scene,clip);
 }
 check(ReplayDetails.week(base),"Scene needs a shared track");
 return validated(base,view,scene,strict);
}

static final int CODE_LIMIT=MAX_PACKET+16;

private static boolean privateClip(ReplayClip c){
 return c.normalWorld&&c.kind==ReplayDetails.HCW&&c.rich&&!c.unconfirmed&&!c.publicTrack&&!c.test;
}

static byte[] shareCode(ReplayClip c) throws IOException{
 check(privateClip(c),"Not a local replay");
 c.bank=null;
 c.names.onlyOpponent(c.pkVictim);
 byte[] base=encodePrivate(c);
 var body=packet(base,publicView(base,c.pov,MAX_FILE),SavedInstances.encode(c,base),true);
 return ByteBuffer.allocate(body.length+16).putInt(0x48434b31).putLong(c.score.gp).putInt(c.score.hit).put(body).array();
}

static RealViewPacket readCode(byte[] data) throws IOException{
 check(between(data.length,40,CODE_LIMIT),"Bad share size");
 var in=ByteBuffer.wrap(data);
 check(in.getInt()==0x48434b31,"Unknown share format");
 long gp=in.getLong();
 int hit=in.getInt();
 check(gp>=-1&&between(hit,-1,65535),"Bad replay score");
 var p=unpack(Arrays.copyOfRange(data,16,data.length),false,1);
 p.expanded.score.gp=gp; p.expanded.score.hit=hit;
 return p;
}

ReplayClip codeClip(){ return expanded;}

static byte[] block(ReplayClip clip,boolean edited) throws IOException{
 byte[] base=encodePrivate(clip);
 var track=clip.pov;
 byte[] view=track==null?null:(edited?forDisplay(track):track).checkedRecording(base);
 return packet(base,view,SavedInstances.encode(clip,base),true);
}

static RealViewPacket block(byte[] data,boolean edited) throws IOException{
 return unpack(data,false,edited?3:2);
}

static RealViewPacket readGroup(byte[] data) throws IOException{ return unpack(data,false,4);}

private static byte[] camera(byte[] base,byte[] view,boolean strict) throws IOException{
 if(view==null) return null;
 try{
   requirePublic(view,base);
   return view;
 } catch(IOException|RuntimeException invalid){
   if(strict) throw new IOException("Invalid public camera",invalid);
   return null;
 }
}

static RealViewPacket saved(byte[] base,byte[] view,byte[] scene) throws IOException{
 check(base.length>=2 &&(base.length<=LIMIT || ReplayDetails.week(base)),
     "Invalid saved replay length");
 return validated(base,view,scene,false);
}

private static RealViewPacket validated(byte[] base,byte[] view,byte[] scene,boolean strict) throws IOException{
 ReplayClip clip=decodePublic(base);
 if(!ReplayDetails.week(base)) return new RealViewPacket(base,null,null,clip);
 if(scene!=null&&!SavedInstances.restoreShared(clip,base,scene)){
   check(!strict,"Invalid public scene");
   scene=null;
 }
 return new RealViewPacket(base,camera(base,view,strict),scene,clip);
}

ReplayClip publicClip() throws IOException{ return expanded!=null?expanded:decodePublic(base);}

private static ReplayClip decodePublic(byte[] base) throws IOException{
 var clip=decode(base);
 check(validRelayPayload(clip),"Invalid public replay payload");
 return clip;
}

static byte[] encode(byte[] base,Timeline recording,int budget){
 return join(base,publicView(base,recording,Math.min(LIMIT,budget)-PREFIX-base.length));
}

private static byte[] publicView(byte[] base,Timeline recording,int room){
 if(room<=0||recording==null||!recording.hasCamera()) return null;
 try{
   return camera(base,forDisplay(recording).encodeWithin(base,room),false);
 } catch(IOException|RuntimeException unavailable){
   return null;
 }
}

static Timeline forDisplay(Timeline source){
 var out=new Timeline();
 for(int channel=0;channel<COUNT;channel++){
   if(!shareable(channel)) continue;
   int[] previous=null;
   var display=out.reserve(channel,source.total(channel));
   for(Row row:source.rows(channel)){
     var values=Schema.visible(channel,row.v);
     if(channel!=CAM&&channel!=POINTER&&!event(channel)&&Arrays.equals(previous,values)) continue;
     display.add(values==row.v?row:new Row(row.t,values));
     previous=values;
   }
 }
 return out;
}

static RealViewPacket read(byte[] packet) throws IOException{ return unpack(packet,false,0);}

static RealViewPacket received(byte[] bytes) throws IOException{ return unpack(bytes,true,0);}

ReplayClip preview(UUID id,ReplayClip clip){
 clip.remote=true; clip.playedId=id;
 clip.stats=Stats.forClip(clip);
 Timeline.attach(clip,companion,base);
 return clip;
}

RecentDeaths.Death entry(UUID id,ReplayClip clip,long at,long expires,boolean visible){
 clip.remote=true;
 return new RecentDeaths.Death(id,clip,this,at,expires,visible);
}
}
