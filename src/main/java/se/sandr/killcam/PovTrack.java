package se.sandr.killcam;

import static se.sandr.killcam.ReplayCodec.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.zip.*;
import lombok.RequiredArgsConstructor;

final class PovTrack{
 static final int MAGIC=0x504f5601,MAX_FILE=256*1024,MAX_RAW=512*1024;
 static final int CAM=0,POINTER=1,CLICKS=2,ACTION=3,VITAL=4,BAG=5,GEAR=6,PANEL=7,
     ICONS=8,MENU=9,DEST=10,MINIMAP=11,LAYOUT=12,SOUND=13,PROJECTILE=14,
     DRAG=15,STATUS=16,DROPS=17,BUFFS=18,OPTIONS=19,HOVER=20,DOTS=21,
     TOOLTIP=22,COUNT=23;
 private static final int[] END_CHANNEL={MINIMAP,LAYOUT,SOUND,PROJECTILE,DRAG,COUNT};

 private static final int[][] GROUPS={
     { CAM,MINIMAP },
     { POINTER,CLICKS,ACTION },
     { VITAL,BAG,GEAR,PANEL,ICONS,MENU,DEST,LAYOUT },
     { SOUND },{ PROJECTILE },
     { DRAG,STATUS,DROPS,BUFFS,OPTIONS,HOVER,DOTS,TOOLTIP }
 };

 // Bounds in protocol order. Each row covers the same ids in both tables.
 static final int[] WIDTHS={
     12,3,3,6,16,56,22,6,                 // camera through panel
     6*144,5+3*16,2,2,PovLayout.SIZE,  // icons through layout
     4,8,4,8,PovNumbers.MAX,PovNumbers.MAX,  // sound through buffs
     1+3*16,6,2*ReplayCrowd.PLAYER_LIMIT,PovBooks.MAX  // options through tooltip
 };
 static final int[] LIMITS={
     1024,1152,256,256,900,240,240,520,
     160,240,720,1024,768,
     512,4096,240,420,900,240,
     240,800,128,300
 };
 static final int[] NONE=new int[0];

 private static boolean accepts(int id,int length){
   if(length==0) return !event(id);
   if(length<0 || length>WIDTHS[id]) return false;
   switch(id){
     case ICONS: return length%6==0;
     case MENU: return length>=5 &&(length-5)%3==0;
     case OPTIONS: return length>=4 &&(length-4)%3==0;
     case TOOLTIP: return length>=8 &&(length-8)%3==0;
     case DROPS:
     case BUFFS: return length%PovNumbers.STEP==0;
     case DOTS: return length%2==0;
     default: return length==WIDTHS[id];
   }
 }

 static boolean shareable(int ch){ return ch>=CAM && ch<=HOVER || ch==TOOLTIP; }

 private static final int MAX_CELLS=180000;
 private static final byte[] EMPTY_HEADER=new byte[8];

 @RequiredArgsConstructor
 static final class Row{
   final int t;
   final int[] v;
 }

 static boolean validOrb(Row row,int slot){
   return row!=null && row.v.length==WIDTHS[VITAL] && PovSchema.between(row.v[slot],0,255)
       && PovSchema.between(row.v[slot+1],1,99);
 }

 private final List<ReplayClip.Track<Row>>channels=new ArrayList<>(COUNT);

 PovTrack(){
   for(int i=0; i<COUNT; i++) channels.add(new ReplayClip.Track<>(row -> row.t));
 }

 static boolean event(int ch){ return ch==CLICKS || ch==ACTION || ch==SOUND || ch==PROJECTILE; }

 ReplayClip.Track<Row>rows(int channel){ return channels.get(channel); }

 List<Row>reserve(int channel,int count){
   var rows=rows(channel);
   rows.ensureCapacity(count);
   return rows;
 }

 Row row(int channel,int t){ return rows(channel).atOrBefore(t); }

 private static int[] values(Row row){ return row==null ? NONE : row.v; }

 int[] at(int channel,int t){ return values(row(channel,t)); }

 int lastObservation(){
   int last=0;
   for(var rows : channels) last=Math.max(last,rows.lastTime());
   return last;
 }

 int total(int ch){ return rows(ch).size(); }

 boolean hasCamera(){
   for(Row row : rows(CAM)) if(row.v.length==WIDTHS[CAM]) return true;
   return false;
 }

 @RequiredArgsConstructor
 static class Sample{
   private final PovTrack tape;
   final int t;
   private final Row[] rows=new Row[COUNT];
   private int resolved;

   void syncHealth(ReplayClip clip){
     if(clip==null || clip.pov!=tape) return;
     Row recorded=row(VITAL);
     if(recorded==null || recorded.v.length!=WIDTHS[VITAL]) return;
     var stats=clip.levels.atSample(t);
     var v=recorded.v;
     int prayer=v[2],maxPrayer=v[3];
     if(stats!=null && !stats.usePrayerOrb(recorded)){
       int base=stats.state.base(ReplayLevels.PRAYER);
       if(base>=1 && base<=99){
         prayer=stats.state.current(ReplayLevels.PRAYER);
         maxPrayer=base;
       }
     }
     var hp=clip.frames.isEmpty() ? null : clip.healthAt(t,recorded);
     if((hp==null || v[0]==hp.hp && v[1]==hp.max) && v[2]==prayer && v[3]==maxPrayer) return;
     v=v.clone();
     if(hp!=null){ v[0]=hp.hp; v[1]=hp.max; }
     v[2]=prayer;
     v[3]=maxPrayer;
     rows[VITAL]=new Row(recorded.t,v);
   }

   Row row(int channel){
     int bit=1<<channel;
     if((resolved&bit)==0){
       rows[channel]=tape.row(channel,t);
       resolved|=bit;
     }
     return rows[channel];
   }

   int[] at(int channel){ return values(row(channel)); }
 }

 Sample sample(int t){ return new Sample(this,t); }

 static final class Buffer{
   private static final int RETAIN=20000;

   @RequiredArgsConstructor
   private static final class Saved{
     final long t;
     final int[] data;
   }

   private final List<Deque<Saved>>input=new ArrayList<>(COUNT);
   private final int[] shortRow=new int[3];
   private boolean closed;

   Buffer(){
     for(int i=0; i<COUNT; i++) input.add(new ArrayDeque<>());
   }

   void put(int channel,long t,int... data){ putPrefix(channel,t,data,data.length); }

   synchronized void put(int channel,long t,int a,int b){
     shortRow[0]=a; shortRow[1]=b;
     putPrefix(channel,t,shortRow,2);
   }

   synchronized void put(int channel,long t,int a,int b,int c){
     shortRow[0]=a; shortRow[1]=b; shortRow[2]=c;
     putPrefix(channel,t,shortRow,3);
   }

   void clear(long t,int first,int second){
     put(first,t,NONE);
     put(second,t,NONE);
   }

   void clear(long t,int... channels){ for(int channel : channels) put(channel,t,NONE); }

   synchronized void putPrefix(int channel,long t,int[] data,int length){
     if(closed || length>data.length || !accepts(channel,length)) return;
     var q=input.get(channel);
     boolean state=!event(channel);
     Saved last=q.peekLast();
     if(last==null){
       if(channel>=DRAG && length==0) return;
     } else {
       t=Math.max(t,last.t);
       if(state && Arrays.equals(last.data,0,last.data.length,data,0,length)) return;
       if(state && t==last.t) q.removeLast();
     }
     while(q.size()>=LIMITS[channel]) q.removeFirst();
     long cutoff=t-RETAIN;
     Saved previous=null;
     while(!q.isEmpty() && q.getFirst().t<cutoff) previous=q.removeFirst();
     if(state && previous!=null &&(q.isEmpty() || q.getFirst().t>cutoff)) q.addFirst(previous);
     q.addLast(new Saved(t,length==0 ? NONE : Arrays.copyOf(data,length)));
   }

   synchronized void close(){
     closed=true;
     for(var q : input) q.clear();
   }

   synchronized PovTrack take(long start,int earliest){
     if(closed) return null;
     var track=new PovTrack();
     long begin=start+earliest,end=start+ReplayClip.LENGTH;
     for(int ch=0; ch<COUNT; ch++){
       var queue=input.get(ch);
       var out=track.reserve(ch,queue.size());
       Saved initial=null;
       for(Saved row : queue){
         if(row.t>end) break;
         if(row.t<begin){
           if(!event(ch)) initial=row;
           continue;
         }
         if(initial!=null && row.t>begin) out.add(new Row(earliest,initial.data));
         initial=null;
         out.add(new Row((int)(row.t-start),row.data));
       }
       if(initial!=null) out.add(new Row(earliest,initial.data));
     }
     return track.hasCamera() ? track : null;
   }
 }

 static int crc(byte[] data){ return data.length==0 ? 0 : checksum(data,null,0); }

 private static List<Row>fitCounters(List<Row>rows,int budget){
   List<Row>result=new ArrayList<>();
   for(int interval=40; interval<=160; interval*=2){
     result.clear();
     Row last=null;
     int used=0;
     for(int k=0; k<rows.size(); k++){
       Row row=rows.get(k);
       if(last!=null
           && k+1<rows.size()
           && row.t-last.t<interval
           && sameValues(row.v,last.v)) continue;
       if((used+=row.v.length)>budget) break;
       result.add(row);
       last=row;
     }
     if(used<=budget) return result;
   }
   return List.of();
 }

 private static boolean sameValues(int[] a,int[] b){
   if(a.length!=b.length) return false;
   for(int i=0; i<a.length; i+=PovNumbers.STEP)
     if(a[i]!=b[i] ||(a[i]>0 && a[i+4]!=b[i+4])) return false;
   return true;
 }

 byte[] encode(byte[] base) throws IOException{ return encodeWithin(base,MAX_FILE); }

 private int lastGroup(){
   for(int ch=DRAG; ch<COUNT; ch++)
     for(Row row : rows(ch)) if(row.v.length!=0) return 5;
   return total(PROJECTILE)>0 ? 4 : total(SOUND)>0 ? 3 : 2;
 }

 byte[] encodeWithin(byte[] base,int limit) throws IOException{
   return new Packet().encode(base,lastGroup(),Math.min(limit,MAX_FILE));
 }

 // The compressed groups append to this stream. Fill in their lengths
 // after finish() and return the prefix through the last accepted group.
 private final class Packet extends ByteArrayOutputStream{
   private BufferedOutputStream fields;
   private int cells;
   private List<? extends List<Row>>selected=channels;

   private void integer(int n) throws IOException{ writeUnsigned(fields,Integer.toUnsignedLong(n)); }

   private void channel(int id,List<Row>rows) throws IOException{
     check(rows.size()<=LIMITS[id],"POV channel limit");
     integer(rows.size());
     int[] previous=NONE;
     int time=0;
     for(Row row : rows){
       int[] value=row.v;
       cells+=value.length;
       check(cells<=MAX_CELLS && accepts(id,value.length) && row.t>=time
           && row.t<=ReplayClip.LENGTH,"POV sample bounds");
       if(id>=SOUND) PovSchema.check(id,value,false);
       integer(row.t-time);
       integer(value.length);
       int next=0;
       for(int j=0; j<value.length; j++){
         int diff=value[j]-(j<previous.length ? previous[j] : 0);
         if(diff==0) continue;
         integer(1+j-next);
         next=j+1;
         integer((diff<<1)^(diff>>31));
       }
       integer(0);
       previous=value;
       time=row.t;
     }
   }

   byte[] encode(byte[] base,int last,int limit) throws IOException{
     int version=total(LAYOUT)>0 ? 2 : total(MINIMAP)>0 ? 1 : 0;
     int end=END_CHANNEL[last==2 ? version : last];
     int checksum=crc(base);
     write(EMPTY_HEADER);
     int rawBytes=0,accepted=0;
     var zip=new Deflater();
     try(var body=new DeflaterOutputStream(this,zip)){
       fields=new BufferedOutputStream(body,2048);
       for(int group=0; group<=last; group++){
         boolean include=true;
         if(group==3 || group==4){
           int ch=GROUPS[group][0],size=total(ch);
           include=size>0 && size<=LIMITS[ch] && cells+size*WIDTHS[ch]<=MAX_CELLS;
         }
         if(group==5 && !fitDetails(MAX_CELLS-cells)) break;
         int start=count;
         write(EMPTY_HEADER,0,4);
         zip.reset();
         for(int ch : GROUPS[group])
           if(ch<end) channel(ch,include ? selected.get(ch) : List.of());
         fields.flush();
         body.finish();
         rawBytes+=zip.getTotalIn();
         if(rawBytes>MAX_RAW || count>limit) break;
         ByteBuffer.wrap(buf).putInt(start,count-start-4);
         if(group>=2 && include){
           accepted=count;
           if(group>2) version=group;
         }
       }
     } finally{ zip.end(); }
     // Older versions omit the empty map/layout columns from the mandatory blocks.
     if(version<2 && last>2){
       reset();
       cells=0;
       selected=channels;
       return encode(base,2,limit);
     }
     check(accepted>0,"POV limit");
     ByteBuffer.wrap(buf).putInt(MAGIC+version).putInt(checksum);
     return Arrays.copyOf(buf,accepted);
   }

   private boolean fitDetails(int room){
     int drops=0,buffs=0;
     for(int ch=DRAG; ch<COUNT; ch++){
       if(total(ch)>LIMITS[ch]) return false;
       for(Row row : rows(ch)){
         if(ch==DROPS) drops+=row.v.length;
         else if(ch==BUFFS) buffs+=row.v.length;
         else if((room-=row.v.length)<0) return false;
       }
     }
     if(drops+buffs>room){
       List<List<Row>>trimmed=new ArrayList<>(channels);
       int share=(int)((long) room*drops/(drops+buffs));
       trimmed.set(DROPS,fitCounters(rows(DROPS),share));
       trimmed.set(BUFFS,fitCounters(rows(BUFFS),room-share));
       selected=trimmed;
     }
     return true;
   }
 }

 // One cursor consumes all groups. Verification retains at most one row at a
 // time and cannot publish a partially valid track.
 private static final class Input{
   ByteBuffer block;
   int cells;
   boolean camera;

   int bound(int limit) throws IOException{
     long value=readUnsigned(block,32);
     check(value>=0 && value<=limit,"POV bound");
     return (int)value;
   }

   void channel(int id,PovTrack target,boolean shared) throws IOException{
     int count=bound(LIMITS[id]),time=0;
     var rows=target==null ? null : target.reserve(id,count);
     int[] value=NONE;
     for(int i=0; i<count; i++){
       time+=bound(ReplayClip.LENGTH-time);
       int length=bound(WIDTHS[id]);
       cells+=length;
       check(cells<=MAX_CELLS && accepts(id,length),"POV sample bounds");
       if(rows!=null || value.length!=length) value=Arrays.copyOf(value,length);
       int index=0;
       for(int step;(step=bound(length-index))!=0; ){
         index+=step;
         int delta=(int) readUnsigned(block,32);
         value[index-1]+=(delta>>>1)^-(delta&1);
       }
       PovSchema.check(id,value,shared);
       if(rows!=null) rows.add(new Row(time,value));
       if(id==CAM && length>0) camera=true;
     }
   }
 }

 private static void read(byte[] payload,byte[] base,PovTrack target,boolean shared) throws IOException{
   check(payload!=null,"Missing replay camera");
   check(payload.length>=8 && payload.length<=MAX_FILE,"POV size");
   var in=ByteBuffer.wrap(payload);
   int version=in.getInt()-MAGIC;
   check(version>=0 && version<END_CHANNEL.length && in.getInt()==crc(base),"POV source mismatch");
   int count=Math.max(3,version+1),budget=MAX_RAW;
   var input=new Input();
   for(int group=0; group<count; group++){
     check(in.remaining()>=4,"POV block");
     int size=in.getInt();
     check(size>=1 && size<=in.remaining(),"POV block");
     input.block=inflate(take(in,size),budget,false);
     budget-=input.block.remaining();
     for(int id : GROUPS[group])
       if(id<END_CHANNEL[version]) input.channel(id,target,shared);
     check(!input.block.hasRemaining(),"POV trailing section");
   }
   check(!in.hasRemaining(),"POV trailing data");
   check(input.camera,"Missing replay camera");
 }

 static PovTrack playable(byte[] extra,byte[] base) throws IOException{
   var track=new PovTrack();
   read(extra,base,track,false);
   return track;
 }

 static void requirePublic(byte[] extra,byte[] base) throws IOException{
   read(extra,base,null,true);
 }

 byte[] checkedRecording(byte[] base) throws IOException{
   byte[] extra=encode(base);
   read(extra,base,null,false);
   return extra;
 }

 static void attach(ReplayClip clip,byte[] extra,byte[] base){
   if(extra==null) return;
   try{
     clip.pov=playable(extra,base);
   } catch(IOException|RuntimeException unavailable){
     clip.pov=null;
   }
 }
}
