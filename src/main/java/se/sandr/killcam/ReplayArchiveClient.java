package se.sandr.killcam;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.*;
import lombok.RequiredArgsConstructor;
import okhttp3.*;
import static se.sandr.killcam.RealViewPacket.*;
import static se.sandr.killcam.ReplayCodec.check;

final class ReplayArchiveClient implements AutoCloseable{
 static final long RETENTION_MS=ReplayNames.WEEK_MS;
 static final int PAGE_SIZE=40;
 static final String HEADER="HCW-History";
 private static final int PAGE_BYTES=PAGE_SIZE*96;
 private final OkHttpClient http;
 private final HttpUrl endpoint;
 private final ReplayNetwork.Scope requests=new ReplayNetwork.Scope();
 volatile int sources=ReplayDetails.HCW;

 @RequiredArgsConstructor
 enum Order{
   NEWEST("newest","Newest"),TOTAL("total","Highest total"),BANK("bank","Highest bank");

   final String query;
   private final String label;

   @Override public String toString(){ return label; }
 }

 static final class Entry extends RecentDeaths.Identity{
   final int total;
   final long bank;

   Entry(long id,long at,String name,int revision,boolean pk,int total,long bank,int kind){
     super(new UUID(0,id),at,pk,name,kind,revision);
     this.total=total;
     this.bank=bank;
   }

   long sequence(){ return id.getLeastSignificantBits(); }

   long rank(Order order){
     if(order==Order.BANK) return bank;
     return order==Order.TOTAL ?(total==0 ? -1 : total) : 0;
   }

   long expiresAt(){ return receivedAt+RETENTION_MS; }

   void select(RecentDeaths.Death death){
     if(death.fromRelay && kind==death.kind && revision==death.revision && pk==death.pk
         && id.equals(death.id) && near(death)){
       death.archiveSelection=this;
       if(death.filterTotal==0) death.filterTotal=total;
     }
   }
 }

 ReplayArchiveClient(OkHttpClient http,HttpUrl endpoint){
   this.http=ReplayNetwork.timed(http,10);
   this.endpoint=endpoint;
 }

 CompletableFuture<List<Entry>>nearby(Entry selected){
   long before=Math.min(Long.MAX_VALUE-PAGE_SIZE/2,selected.sequence())+PAGE_SIZE/2;
   return listing(Order.NEWEST,before,0).thenApply(page -> page.entries);
 }

 @RequiredArgsConstructor
 static final class Page{
   static final Page EMPTY=new Page(List.of(),null);
   final List<Entry>entries;
   final Entry next;
 }

 CompletableFuture<Page>listing(Order order,Entry before){
   return listing(order,before==null ? 0 : before.sequence(),before==null ? 0 : before.rank(order));
 }

 private CompletableFuture<Page>listing(Order order,long before,long rank){
   if(sources==0) return CompletableFuture.completedFuture(Page.EMPTY);
   var url=endpoint.newBuilder().addQueryParameter("history",Long.toString(before))
       .addQueryParameter("sort",order.query)
       .addQueryParameter("rank",Long.toString(rank)).build();
   return get(url,PAGE_BYTES,bytes ->{
     if(bytes.length==0) return Page.EMPTY;
     var page=parsePage(bytes,order,before,rank);
     Entry next=page.size()==PAGE_SIZE ? page.get(PAGE_SIZE-1) : null;
     page.removeIf(e ->(e.kind&sources)==0);
     return new Page(page,next);
   });
 }

 private static List<Entry>parsePage(byte[] bytes,Order order,long before,long cursorRank) throws IOException{
   var entries=new ArrayList<Entry>();
   var ids=new HashSet<Long>();
   long lastId=before==0 ? Long.MAX_VALUE : before;
   long lastRank=before==0 ? Long.MAX_VALUE : cursorRank;
   try{
     for(String line : new String(bytes,StandardCharsets.US_ASCII).split("\n")){
       var field=line.split("\t",-1);
       check(field.length>=7 && field.length<=9 &&(field.length!=9 || "1".equals(field[8]))
           && entries.size()<PAGE_SIZE,"Invalid history page");
       long id=Long.parseLong(field[0]),at=Long.parseLong(field[1]);
       int revision=Integer.parseInt(field[2]),total=Integer.parseInt(field[5]);
       boolean pk="1".equals(field[3]);
       long bank=Long.parseLong(field[6]);
       check(id>0 && ids.add(id) && at>0 && at<=Long.MAX_VALUE-RETENTION_MS
           && revision>=1 && revision<=65535 &&(pk || "0".equals(field[3]))
           && total>=0 && total<=3000 && bank>=-1 && ReplayNames.valid(field[4]),"Invalid history entry");
       int kind=field.length>=8 ? ReplayDetails.mask(field[7]) : ReplayDetails.HCW;
       check(ReplayDetails.known(kind) &&(kind==ReplayDetails.HCW || !pk),"Invalid death category");
       var entry=new Entry(id,at,field[4],revision,pk,total,bank,kind);
       long rank=entry.rank(order);
       check(rank<lastRank || rank==lastRank && id<lastId,"Unsorted history page");
       entries.add(entry);
       lastId=id;
       lastRank=rank;
     }
   } catch(NumberFormatException invalid){
     throw new IOException("Invalid history entry",invalid);
   }
   return entries;
 }

 static ReplayClip decodePublic(RealViewPacket packet) throws IOException{ return packet.publicClip(); }

 static final class LowMemoryException extends IllegalStateException{}

 CompletableFuture<RecentDeaths.Death>download(Entry entry,BooleanSupplier lowMemory){
   if(lowMemory.getAsBoolean()) return CompletableFuture.failedFuture(new LowMemoryException());
   var url=endpoint.newBuilder().addQueryParameter("replay",Long.toString(entry.sequence())).build();
   return get(url,MAX_PACKET,bytes ->{
     if(lowMemory.getAsBoolean()) throw new LowMemoryException();
     var packet=received(bytes);
     var clip=decodePublic(packet);
     long remaining=Math.min(RETENTION_MS,entry.expiresAt()-System.currentTimeMillis());
     check(remaining>0 &&(sources&clip.kind)!=0 && entry.identifies(clip),
         "Invalid or expired archived replay");
     clip.archiveTotalLevel=entry.total;
     return packet.entry(entry.id,clip,entry.receivedAt,KillCamRuntime.now()+remaining,true);
   });
 }

 static final class TemporaryFailure extends IOException{
   final int minimumDelay;
   TemporaryFailure(IOException cause){ this(cause,0); }
   TemporaryFailure(Response response){ this(new IOException("HTTP "+response.code()),ReplayNetwork.retryAfterMillis(response)); }
   TemporaryFailure(IOException cause,int delay){
     super(cause);
     minimumDelay=delay;
   }
 }

 interface Parse<T>{ T read(byte[] bytes) throws IOException; }

 private synchronized<T>CompletableFuture<T>get(HttpUrl url,int limit,Parse<T>parse){
   var request=ReplayRelay.request(url,sources);
   if(url.queryParameter("history")!=null) request.header(INDEX_HEADER,"1");
   return requests.request(http.newCall(request.build()),value ->{
     var body=value.body();
     int code=value.code();
     if(code==408 || code>=500 && code<600){
       int delay=ReplayNetwork.retryAfterMillis(value);
       if(delay>=0) throw new TemporaryFailure(new IOException("History unavailable: HTTP "+code),delay);
     }
     int allowed=limit==MAX_PACKET && !"1".equals(value.header(SCENE_HEADER))
         ? ReplayCodec.LIMIT : limit;
     if(!url.equals(value.request().url()) || code!=200
         || !"1".equals(value.header(HEADER)) || body==null || body.contentLength()>allowed)
       throw new IOException("History unavailable: HTTP "+code);
     byte[] bytes;
     try{
       bytes=ReplayNetwork.read(body,allowed);
     } catch(IOException interrupted){
       throw new TemporaryFailure(interrupted);
     }
     check(bytes.length<=allowed &&(allowed==limit || !expanded(bytes)),"Invalid history response size or format");
     return parse.read(bytes);
   },TemporaryFailure::new);
 }

 synchronized void reset(int mask){
   sources=mask;
   requests.cancel();
 }

 @Override public synchronized void close(){ requests.close(); }
}
