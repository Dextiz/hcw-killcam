package se.sandr.killcam;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.*;
import se.sandr.killcam.Library.Entry;
import java.util.concurrent.*;
import lombok.*;
import se.sandr.killcam.KillCamRuntime.Sample;
import static java.nio.file.StandardOpenOption.*;
import static se.sandr.killcam.ReplayClip.*;

final class LocalBuffer implements AutoCloseable{
private static final int PARTS=1023,LIMIT=ReplaySequence.LIMIT-RealViewPacket.MAX_PACKET-8*(PARTS+2);
// Four pending blocks plus a save and the following session boundary.
private interface Save extends Runnable{}
private final LinkedBlockingDeque<Runnable> jobs=new LinkedBlockingDeque<>(6);
private final ThreadPoolExecutor io=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,
   jobs,Engine.daemon("hcw-local-history"),new ThreadPoolExecutor.DiscardPolicy());
private final NavigableMap<Long,Integer>deaths=new TreeMap<>();
private ArrayDeque<Sample>rows=new ArrayDeque<>();
private Library owner;
private FileChannel file;
private long cursor;
private final Deque<Block>blocks=new ArrayDeque<>();

@RequiredArgsConstructor
private static final class Block{
 final long start,end,offset;
 final int size;
}

synchronized void append(Sample frame,int seconds,Library store){
 boolean disabled=seconds<=0||store==null;
 if(owner==null&&disabled) return;
 long now=frame.time;
 var last=rows.peekLast();
 if(owner!=null && (owner!=store || last!=null && (!last.sameSession(frame) || now<last.time))) reset();
 if(!deaths.isEmpty()) deaths.headMap(now-Recorder.CONFIRM_WINDOW-2*BEFORE).clear();
 if(disabled){
   if(owner!=null&&deaths.isEmpty()) reset();
   rows.clear();
   return;
 }
 owner=store;
 if(frame.death) deaths.put(now,seconds);
 if(!rows.isEmpty()){
   long start=rows.getFirst().time;
   if(now-last.time>Recorder.LOAD_GRACE_MS) rows.clear();
   else{
     boolean cut=frame.death||frame.sceneCut||!last.sameMap(frame);
     if(now-start>BEFORE) flush(start+BEFORE,seconds,true);
     if(cut||now-start==BEFORE||rows.size()>=MAX_FRAMES-1) flush(now,seconds,false);
   }
 }
 rows.add(frame);
}

private void flush(long end,int seconds,boolean carry){
 long keep=end-1000L*seconds;
 for(var mark:deaths.entrySet()) keep=Math.min(keep,mark.getKey()-1000L*mark.getValue()-Recorder.LOAD_GRACE_MS);
 var last=rows.getLast();
 var seed=last.project(end,last.state.quiet(last.state.visible),true);
 if(end>rows.getFirst().time&&jobs.size()<4){
   rows.add(seed);
   seal(owner,rows,seed.copy(),keep);
 }
 rows=new ArrayDeque<>();
 if(carry) rows.add(seed);
}

private void seal(Library store,ArrayDeque<Sample>input,Sample end,long keep){
 // The live camera may have rolled over or closed before the writer starts.
 long start=end.time-BEFORE;
 var pov=end.pov==null?null:end.pov.take(start,(int)(input.getFirst().time-start));
 end.pov=null;
 io.execute(()->{
   try{
     var clip=new ReplayClip(end,null,0);
     clip.test=true; clip.score=new Score();
     clip.bank=null;
     clip.record(input,end);
     clip.pov=pov;
     if(clip.pov!=null){
       for(int i=0;i<Timeline.COUNT;i++) clip.pov.rows(i).removeIf(row->row.t>=BEFORE);
       if(!clip.hasRealView()) clip.pov=null;
     }
     byte[] body=RealViewPacket.block(clip,false);
     if(file==null) file=store.folder().createTempFile("history",".tmp").openFileChannel(READ,WRITE,DELETE_ON_CLOSE);
     if(cursor%LIMIT+body.length>LIMIT) cursor+=LIMIT-cursor%LIMIT;
     while(!blocks.isEmpty() && (blocks.size()>=2*PARTS || blocks.getFirst().end<=keep
        ||cursor+body.length-blocks.getFirst().offset>LIMIT))
       blocks.removeFirst();
     file.position(cursor%LIMIT);
     var buf=ByteBuffer.wrap(body);
     while(buf.hasRemaining()) file.write(buf);
     blocks.addLast(new Block(end.time-BEFORE+clip.firstTime,end.time,cursor,body.length));
     cursor+=body.length;
   } catch(IOException|RuntimeException|OutOfMemoryError ignored){ clear();}
 });
}

synchronized void save(Library store,Entry e,ReplayClip original,Runnable refresh){
 long death=original.recordedAt;
 var mark=deaths.ceilingKey(death);
 if(owner!=store||mark==null||mark-death>Recorder.LOAD_GRACE_MS||!original.isOwnDeath()||original.test) return;
 long start=death-1000L*deaths.remove(mark),end=death-BEFORE+original.firstTime;
 if(jobs.size()<5) write(store,e,start,end).thenRun(refresh);
}

synchronized CompletableFuture<Entry> snapshot(Library store,int seconds){
 if(owner!=store||seconds<=0||rows.isEmpty()||jobs.size()>=4) return CompletableFuture.completedFuture(null);
 var last=rows.getLast();
 flush(last.time,seconds,true);
 return write(store,new Entry(UUID.randomUUID(),0,false,last.name,"",RecentDeaths.Delivery.LOCAL,0,0,0),last.time-1000L*seconds,last.time);
}

private CompletableFuture<Entry> write(Library store,Entry e,long start,long end){
 var result=new CompletableFuture<Entry>();
 io.execute((Save)()->{
   long at=end;
   var selected=new ArrayDeque<Block>();
   for(var it=blocks.descendingIterator();it.hasNext()&&at>start&&selected.size()<PARTS;){
     var part=it.next();
     if(part.start>=at) continue;
     if(part.end<at) break;
     selected.addFirst(part);
     at=part.start;
   }
   if(selected.isEmpty()){ result.complete(null); return;}
   try(var out=new Extended.Writer(store.folder(),e.id,false)){
     for(var part:selected){
       var body=ByteBuffer.allocate(part.size);
       file.position(part.offset%LIMIT);
       while(body.hasRemaining()) if(file.read(body)<0) throw new EOFException();
       out.add((int)(BEFORE+Math.max(start,part.start)-part.end),
           (int)(BEFORE+Math.min(end,part.end)-part.end),body.array());
     }
     synchronized(store){ if(e.receivedAt==0||store.find(e.id)!=null) out.commit();}
     result.complete(e);
   } catch(IOException|RuntimeException|OutOfMemoryError error){ result.completeExceptionally(error);}
 });
 return result;
}

private void clear(){
 blocks.clear(); cursor=0;
 if(file!=null) try{ file.close();} catch(IOException ignored){}
 file=null;
}

synchronized void reset(){
 owner=null; rows.clear();
 deaths.clear();
 if(jobs.size()>=4) while(!jobs.isEmpty()&&!(jobs.peekLast() instanceof Save)) jobs.pollLast();
 if(io.getPoolSize()>0) io.execute(this::clear);
}

@Override public synchronized void close(){
 reset();
 io.shutdown();
}
}
