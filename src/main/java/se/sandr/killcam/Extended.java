package se.sandr.killcam;

import java.io.*;
import java.util.*;
import static java.nio.file.StandardCopyOption.*;
import static se.sandr.killcam.Codec.check;
import static se.sandr.killcam.ReplaySequence.*;
import net.runelite.client.util.Filepath;
import se.sandr.killcam.Library.Entry;
import se.sandr.killcam.RecentDeaths.Delivery;

final class Extended{
final Library store;
final Entry entry;
final boolean full,edited;
final int length,death;
private final NavigableMap<Integer,Part>parts=new TreeMap<>();

@lombok.RequiredArgsConstructor
private static final class Part{
 final int from,pos,size;
}

static final class Writer implements AutoCloseable{
 private final Filepath temp,file;
 private final DataOutputStream out;
 private final ReplaySequence limits=new ReplaySequence();

 Writer(Filepath folder,UUID id,boolean edit) throws IOException{
   file=folder.joinSegment(id+(edit?".cut":".extra"));
   temp=folder.createTempFile("clip",".tmp");
   out=new DataOutputStream(new BufferedOutputStream(temp.openOutputStream()));
   out.writeInt(edit?EDIT:HISTORY);
 }

 void add(int from,int to,byte[] block) throws IOException{
   limits.accept(from,to,block.length);
   out.writeShort(from); out.writeShort(to);
   out.writeInt(block.length); out.write(block);
 }

 void commit() throws IOException{
   out.writeInt(0); out.close();
   temp.moveTo(file,ATOMIC_MOVE);
 }

 @Override public void close() throws IOException{
   try{ out.close();}finally{ temp.deleteIfExists();}
 }
}

Extended(Library store,Entry entry,boolean full,ReplayClip original) throws IOException{
 this.store=store; this.entry=entry;
 this.full=full; edited=entry.edited;
 int t=0;
 if(full){
   var limits=new ReplaySequence();
   try(var ch=file().openFileChannel(java.nio.file.StandardOpenOption.READ)){
     var in=new DataInputStream(java.nio.channels.Channels.newInputStream(ch));
     check(in.readInt()==(edited?EDIT:HISTORY),"Wrong recording type");
     long end=ch.size()-4;
     int pos=4;
     while(pos<end){
       long header=in.readLong();
       int from=(int)(header>>>48),n=(int)header;
       parts.put(t,new Part(from,pos+8,n));
       t=limits.accept(from,(int)(header>>>32)&65535,n);
       ch.position(pos+=8+n);
     }
     check(t>0&&pos==end&&in.readInt()==0,"Incomplete recording");
   }
 }
 if(original!=null){
   parts.put(t,new Part(original.firstTime,-1,0));
   death=t+original.eventTime()-original.firstTime;
   t+=original.endTime()-original.firstTime;
 } else death=-1;
 length=t;
 check(length>0&&length<=MAX_TIME,"Invalid duration");
}

private Filepath file() throws IOException{
 return store.folder().joinSegment(entry.id+(edited?".cut":".extra"));
}

int index(int time){ return parts.floorKey(Math.min(length-1,Math.max(0,time)));}
int next(int start){
 Integer next=parts.higherKey(start);
 return next==null?length:next;
}

ReplayClip read(int start) throws IOException{
 var part=parts.get(start);
 ReplayClip clip;
 if(part.pos<0) clip=store.decode(entry,false,true,true).clip;
 else {
   try(var ch=file().openFileChannel(java.nio.file.StandardOpenOption.READ)){
     ch.position(part.pos);
     byte[] body=new byte[part.size];
     new DataInputStream(java.nio.channels.Channels.newInputStream(ch)).readFully(body);
     var packet=RealViewPacket.block(body,edited);
     clip=packet.codeClip();
     check(entry.player.equals(RecentDeaths.playerKey(clip.name)),"Wrong recording owner");
     Timeline.attach(clip,packet.companion,packet.base);
   }
 }
 clip.playbackOffset=part.from-start;
 clip.playedId=entry.id; clip.extended=this;
 return clip;
}

Entry save(int from,int to) throws IOException{
 check(full&&from>=0&&to<=length&&to-from>=1000,"Invalid selection");
 UUID id=UUID.randomUUID();
 RealViewPacket first=null;
 try(var out=new Writer(store.folder(),id,true)){
   for(int t=index(from);t<to;t=next(t)){
     var clip=read(t);
     int a=Math.max(t,from)+clip.playbackOffset,b=Math.min(to,next(t))+clip.playbackOffset;
     var cut=Cut.trim(clip,a,b);
     cut.unconfirmed|=entry.delivery==Delivery.UNCONFIRMED;
     byte[] block=RealViewPacket.block(cut,true);
     var packet=RealViewPacket.block(block,true);
     if(first==null) first=packet;
     out.add(a,b,block);
   }
   out.commit();
   return store.edit(id,first,entry.delivery==Delivery.UNCONFIRMED?Delivery.UNCONFIRMED:Delivery.LOCAL);
 }
}
}
