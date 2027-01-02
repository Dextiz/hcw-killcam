package se.sandr.killcam;

import static se.sandr.killcam.Codec.*;
import java.awt.Color;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import lombok.*;
import net.runelite.client.util.QuantityFormatter;

final class Loot{
static final int RADIUS=Ground.RADIUS,SIDE=Ground.SIDE,MAX=4096,WIRE_SIDE=41;
private static final int INSET=(SIDE-WIRE_SIDE)/2;
static final int STRIDE=14;
private static final Comparator<Drop>NEAREST=Comparator.comparingInt(Drop::distance).thenComparingInt(d->d.tile);
final List<Drop>drops=new ArrayList<>();
private final List<Drop>outer=new ArrayList<>();

static int sceneTile(int wireTile){ return (wireTile/WIRE_SIDE+INSET)*SIDE+wireTile%WIRE_SIDE+INSET;}

@AllArgsConstructor
static final class Stack{
 final int x,y,id;
 final long amount;
}

static final class Drop{
 private static final Color GREEN=new Color(0x99ff99),ORANGE=new Color(0xff9600),PINK=new Color(0xff66b2);
 final int tile,id;
 final long amount;
 final int start;
 int end;
 Color tint;
 boolean stackable;

 Drop(int tile,int id,long amount,int start,int end){
   this.tile=tile; this.id=id;
   this.amount=amount; this.start=start;
   this.end=end;
 }

 void price(long unit){
   tint=unit>10_000_000/amount?PINK:unit>1_000_000/amount?ORANGE:unit>100_000/amount?GREEN:null;
 }

 String label(String name){ return amount==1?name:name+" ("+QuantityFormatter.quantityToStackSize(amount)+")";}

 boolean visible(int time){ return start<=time&&time<end;}
 int key(){ return tile<<16|id;}
 int wireTile(){ return Instance.index(tile/SIDE-INSET,tile%SIDE-INSET,WIRE_SIDE);}

 void write(ByteBuffer out,int index){
   putPair(out,start,end);
   putPair(out,index,id);
   out.putShort((short)(amount>>>32)).putInt((int)amount);
 }

 int distance(){
   int x=tile/SIDE-RADIUS,y=tile%SIDE-RADIUS;
   return x*x+y*y;
 }
}

static final class Recorder{
 private List<Stack>last=List.of();
 private ReplayClip.Location previous;
 private final Map<Integer,Drop>active=new HashMap<>();

 void observe(ReplayClip clip,int time,List<Stack>stacks){
   var base=clip.location(clip.sceneAt(time));
   if(last==stacks&&previous==base) return;
   // Mark old intervals closed. A matching stack below keeps the interval open.
   for(var drop:active.values()) drop.end=time;
   for(Stack s:stacks){
     int tile=Instance.index(s.x-base.x+RADIUS,s.y-base.y+RADIUS,SIDE);
     if(tile<0) continue;
     int key=tile<<16|s.id;
     Drop d=previous==base?active.get(key):null;
     if(d==null||d.amount!=s.amount){
       d=new Drop(tile,s.id,s.amount,time,clip.duration+1);
       List<Drop>layer=d.wireTile()<0?clip.loot.outer:clip.loot.drops;
       if(layer.size()>=MAX) continue;
       layer.add(d);
       active.put(key,d);
     } else d.end=clip.duration+1;
   }
   active.values().removeIf(drop->drop.end==time);
   previous=base; last=stacks;
 }
}

void finish(){
 drops.removeIf(d->d.start==d.end);
 if(!outer.isEmpty()){
   outer.removeIf(d->d.start==d.end);
   outer.sort(NEAREST);
   drops.addAll(outer.subList(0,Math.min(outer.size(),MAX-drops.size())));
   outer.clear();
 }
 drops.sort(NEAREST);
}

void writeScene(ByteBuffer out){ for(Drop d:drops) d.write(out,d.tile);}

boolean includes(Loot base){
 int i=0;
 for(Drop d:drops){
   if(i==base.drops.size()) break;
   Drop b=base.drops.get(i);
   if(d.key()==b.key()&&d.amount==b.amount&&d.start==b.start&&d.end==b.end) i++;
 }
 return i==base.drops.size();
}

byte[] encode(int room){
 if(room<STRIDE+4||drops.isEmpty()||drops.size()>MAX) return EMPTY;
 var raw=ByteBuffer.allocate(STRIDE*drops.size());
 for(Drop d:drops){
   int tile=d.wireTile();
   if(tile>=0) d.write(raw,tile);
 }
 int count=raw.position()/STRIDE;
 if(count==0) return EMPTY;
 try(Block block=new Block(true,raw.position())){
   while(count>0){
     int size=count*STRIDE,n=block.encode(raw.position(size),0);
     boolean compressed=n>=0&&n<size;
     if(!compressed) n=size;
     if(n+4<=room) return ByteBuffer.allocate(n+4).putShort((short)count).putShort((short)n)
           .put(compressed?block.bytes:raw.array(),0,n).array();
     int next=Math.min(count*(room-4)/n,count*15/16);
     while(next>0&&raw.getShort((next-1)*STRIDE+4)==raw.getShort(next*STRIDE+4)) next--;
     count=next;
   }
   return EMPTY;
 }
}

void read(ByteBuffer in,ReplayClip clip) throws IOException{
 check(in.remaining()>=4,"Missing ground items");
 int count=ushort(in),n=ushort(in);
 check(between(count,1,MAX)&&between(n,1,count*STRIDE)&&n<=in.remaining(),
     "Bad ground item length");
 var items=take(in,n);
 int size=count*STRIDE;
 readDrops(n==size?items:inflate(items,size,true,size+1),clip,count,WIRE_SIDE);
 finish();
}

void readDrops(ByteBuffer raw,ReplayClip clip,int count,int side) throws IOException{
 check(between(count,0,MAX)&&raw.remaining()>=count*STRIDE,"Bad item count");
 Map<Integer,Integer>ends=new HashMap<>();
 for(int i=0;i<count;i++){
   int start=raw.getShort(),end=raw.getShort(),tile=raw.getShort(),id=ushort(raw);
   long amount=(long)ushort(raw)<<32|(raw.getInt()&0xffffffffL);
   check(start>=clip.firstTime&&end>start&&end<=clip.duration+1
      &&clip.sceneAt(start)==clip.sceneAt(end-1)&&tile>=0&&tile<side*side
      &&id<=Items.MAX_ID&&between(amount,1,(long)MAX*Integer.MAX_VALUE),
       "Invalid ground item");
   Drop d=new Drop(side==SIDE?tile:sceneTile(tile),id,amount,start,end);
   Integer previous=ends.put(d.key(),end);
   check(previous==null||previous<=start,"Overlapping ground items");
   drops.add(d);
 }
}
}
