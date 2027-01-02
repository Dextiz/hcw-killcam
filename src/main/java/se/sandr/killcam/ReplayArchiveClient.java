package se.sandr.killcam;

import java.io.*;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import lombok.*;
import okhttp3.*;
import static se.sandr.killcam.RealViewPacket.*;
import static se.sandr.killcam.Codec.check;

final class ReplayArchiveClient implements AutoCloseable{
static final long RETENTION_MS=ReplayNames.WEEK_MS;
static final int PAGE_SIZE=40;
static final String HEADER="HCW-History";
private static final int PAGE_BYTES=PAGE_SIZE*96;
private final OkHttpClient http;
private final HttpUrl endpoint;
private final Network.Scope requests=new Network.Scope();
volatile int sources=ReplayDetails.HCW;

@RequiredArgsConstructor
enum Order{
 NEWEST("newest","Newest"),TOTAL("total","Highest total"),BANK("bank","Highest bank");

 final String query;
 private final String label;

 @Override public String toString(){ return label;}
}

static final class Entry extends RecentDeaths.Identity{
 final int total;

 Entry(long id,long at,String name,int revision,boolean pk,int total,long bank,int kind){
   super(new UUID(0,id),at,pk,name,kind,revision);
   this.total=total; this.bank=bank;
 }

 long sequence(){ return id.getLeastSignificantBits();}

 long rank(Order order){
   if(order==Order.BANK) return bank;
   return order==Order.TOTAL ?(total==0?-1:total):0;
 }

 long expiresAt(){ return receivedAt+RETENTION_MS;}

 void select(RecentDeaths.Death death){
   if(death.remote&&kind==death.kind&&revision==death.revision&&pk==death.pk
      &&id.equals(death.id)&&near(death)){
     death.archiveSelection=this;
     if(death.filterTotal==0) death.filterTotal=total;
   }
 }
}

ReplayArchiveClient(OkHttpClient http,HttpUrl endpoint){
 this.http=Network.timed(http,10); this.endpoint=endpoint;
}

private <T>T codes(Request.Builder request,Network.Read<T> read) throws IOException{
 var call=http.newCall(request.url(endpoint.resolve("codes")).build());
 call.timeout().timeout(3,TimeUnit.MINUTES);
 try(var response=call.execute()){
   if(response.code()==405&&"8".equals(call.request().header("HCKC-Code")))
     return codes(request.removeHeader("HCKC-Code"),read);
   check(response.isSuccessful()&&response.body()!=null,"Code unavailable");
   return read.value(response);
 }
}

private byte[] upload(RequestBody body) throws IOException{
 return codes(new Request.Builder().header("HCKC-Code","8").post(body),r->Network.read(r.body(),32));
}

byte[] share(Library store,Library.Entry e,ReplayClip clip,BooleanSupplier valid) throws IOException{
 check(e.delivery==RecentDeaths.Delivery.LOCAL&&e.identifies(clip),"Not a local replay");
 if(!e.edited) return upload(Network.guarded(valid,shareCode(clip)));
 // Keep the verified file open for the entire transfer, including retries.
 var path=store.folder().joinSegment(e.id+".cut");
 try(var file=path.openFileChannel(java.nio.file.StandardOpenOption.READ)){
   var source=java.nio.channels.Channels.newInputStream(file);
   check(e.identifies(ReplaySequence.verify(new BufferedInputStream(source)).codeClip()),"Wrong edit");
   long size=file.position();
   return upload(Network.guarded(valid,size,out->{
     file.position(0);
     out.write(okio.Okio.source(source),size);
   }));
 }
}

Library.Entry importCode(Library store,UUID id,String key,BooleanSupplier valid) throws IOException{
 return codes(new Request.Builder().header("HCKC-Code",key),r->{
   if(!valid.getAsBoolean()) return null;
   var source=r.body().source();
   if(source.peek().readInt()!=ReplaySequence.EDIT){
     var packet=readCode(Network.read(r.body(),CODE_LIMIT));
     if(!valid.getAsBoolean()) return null;
     synchronized(store){
       var saved=store.find(id);
       return saved!=null?saved:store.imported(id,packet);
     }
   }
   var folder=store.folder();
   var tmp=folder.createTempFile("edit",".tmp");
   try{
     try(var out=tmp.openOutputStream()){
       ReplaySequence.copy(new BufferedInputStream(source.inputStream()),out);
     }
     RealViewPacket first;
     try(var saved=new BufferedInputStream(tmp.openInputStream())){ first=ReplaySequence.verify(saved);}
     if(!valid.getAsBoolean()) return null;
     synchronized(store){
       var saved=store.find(id);
       if(saved!=null) return saved;
       var cut=folder.joinSegment(id+".cut");
       boolean fresh=!cut.exists();
       tmp.moveTo(cut,java.nio.file.StandardCopyOption.ATOMIC_MOVE);
       try{ return store.edit(id,first,RecentDeaths.Delivery.IMPORTED);}
       catch(IOException failure){
         if(fresh) cut.deleteIfExists();
         throw failure;
       }
     }
   } finally{ tmp.deleteIfExists();}
 });
}

CompletableFuture<List<Entry>>nearby(Entry selected){
 long before=Math.min(Long.MAX_VALUE-PAGE_SIZE/2,selected.sequence())+PAGE_SIZE/2;
 return listing(Order.NEWEST,before,0).thenApply(page->page.entries);
}

@RequiredArgsConstructor
static final class Page{
 static final Page EMPTY=new Page(List.of(),null);
 final List<Entry>entries;
 final Entry next;
}

CompletableFuture<Page>listing(Order order,Entry before){
 return listing(order,before==null?0:before.sequence(),before==null?0:before.rank(order));
}

private CompletableFuture<Page>listing(Order order,long before,long rank){
 if(sources==0) return CompletableFuture.completedFuture(Page.EMPTY);
 var url=endpoint.newBuilder().addQueryParameter("history",Long.toString(before))
     .addQueryParameter("sort",order.query).addQueryParameter("rank",Long.toString(rank)).build();
 return get(url,PAGE_BYTES,bytes->{
   if(bytes.length==0) return Page.EMPTY;
   var page=parsePage(bytes,order,before,rank);
   Entry next=page.size()==PAGE_SIZE?page.get(PAGE_SIZE-1):null;
   page.removeIf(e->(e.kind&sources)==0);
   return new Page(page,next);
 });
}

private static List<Entry>parsePage(byte[] bytes,Order order,long before,long cursorRank) throws IOException{
 var entries=new ArrayList<Entry>();
 var ids=new HashSet<Long>();
 long lastId=before==0?Long.MAX_VALUE:before,lastRank=before==0?Long.MAX_VALUE:cursorRank;
 try{
   for(String line:new String(bytes,StandardCharsets.US_ASCII).split("\n")){
     var field=line.split("\t",-1);
     check(field.length>=7 && field.length<=9 &&(field.length!=9 || "1".equals(field[8]))
        &&entries.size()<PAGE_SIZE,"Invalid history page");
     long id=Long.parseLong(field[0]),at=Long.parseLong(field[1]);
     int revision=Integer.parseInt(field[2]),total=Integer.parseInt(field[5]);
     boolean pk="1".equals(field[3]);
     long bank=Long.parseLong(field[6]);
     check(id>0&&ids.add(id)&&at>0&&at<=Long.MAX_VALUE-RETENTION_MS
         && revision>=1 && revision<=65535 &&(pk || "0".equals(field[3]))
        &&total>=0&&total<=3000&&bank>=-1&&ReplayNames.valid(field[4]),"Invalid history entry");
     int kind=field.length>=8?ReplayDetails.mask(field[7]):ReplayDetails.HCW;
     check(ReplayDetails.known(kind) &&(kind==ReplayDetails.HCW || !pk),"Invalid death category");
     var entry=new Entry(id,at,field[4],revision,pk,total,bank,kind);
     long rank=entry.rank(order);
     check(rank<lastRank || rank==lastRank && id<lastId,"Unsorted history page");
     entries.add(entry);
     lastId=id; lastRank=rank;
   }
 } catch(NumberFormatException invalid){
   throw new IOException("Invalid history entry",invalid);
 }
 return entries;
}

static ReplayClip decodePublic(RealViewPacket packet) throws IOException{ return packet.publicClip();}

static final class LowMemoryException extends IllegalStateException{}

CompletableFuture<Map<UUID,BufferedImage>>previews(Set<UUID> ids){
 var query=new StringJoiner(",");
 for(var id:ids) query.add(Long.toString(id.getLeastSignificantBits()));
 int w=Library.WIDTH,h=Library.HEIGHT,row=8+3*w*h;
 return get(endpoint.resolve("previews?ids="+query),row*ids.size(),bytes->{
   check(bytes.length%row==0,"Incomplete previews");
   var in=ByteBuffer.wrap(bytes);
   var images=new HashMap<UUID,BufferedImage>();
   while(in.hasRemaining()){
     var id=new UUID(0,in.getLong());
     check(ids.contains(id)&&!images.containsKey(id),"Unexpected preview");
     var image=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
     for(int y=0;y<h;y++) for(int x=0;x<w;x++) image.setRGB(x,y,in.get()<<16|in.getShort()&65535);
     images.put(id,image);
   }
   return images;
 });
}

CompletableFuture<RecentDeaths.Death>download(Entry entry,BooleanSupplier lowMemory){
 return download(entry,lowMemory,(p,c,expires)->p.entry(entry.id,c,entry.receivedAt,expires,true));
}

interface Result<T>{ T read(RealViewPacket packet,ReplayClip clip,long expires);}

<T>CompletableFuture<T>download(Entry entry,BooleanSupplier lowMemory,Result<T> result){
 if(lowMemory.getAsBoolean()) return CompletableFuture.failedFuture(new LowMemoryException());
 var url=endpoint.newBuilder().addQueryParameter("replay",Long.toString(entry.sequence())).build();
 return get(url,MAX_PACKET,bytes->{
   if(lowMemory.getAsBoolean()) throw new LowMemoryException();
   var packet=received(bytes);
   var clip=decodePublic(packet);
   long remaining=Math.min(RETENTION_MS,entry.expiresAt()-System.currentTimeMillis());
   check(remaining>0 &&(sources&clip.kind)!=0&&entry.identifies(clip),
       "Invalid or expired archived replay");
   clip.listedTotal=entry.total;
   return result.read(packet,clip,KillCamRuntime.now()+remaining);
 });
}

static final class TemporaryFailure extends IOException{
 final int minimumDelay;
 TemporaryFailure(IOException cause){ this(cause,0);}
 TemporaryFailure(Response response){ this(new IOException("HTTP "+response.code()),Network.retryAfterMillis(response));}
 TemporaryFailure(IOException cause,int delay){
   super(cause);
   minimumDelay=delay;
 }
}

interface Parse<T>{ T read(byte[] bytes) throws IOException;}

private synchronized<T>CompletableFuture<T>get(HttpUrl url,int limit,Parse<T>parse){
 var request=ReplayRelay.request(url,sources);
 if(url.queryParameter("history")!=null) request.header(INDEX_HEADER,"1");
 var call=http.newCall(request.build());
 if(url.queryParameter("ids")!=null) call.timeout().timeout(2,TimeUnit.SECONDS);
 return requests.request(call,value->{
   var body=value.body();
   int code=value.code();
   if(code==408 || code>=500 && code<600){
     var failure=new TemporaryFailure(value);
     if(failure.minimumDelay>=0) throw failure;
   }
   int allowed=limit==MAX_PACKET&&!"1".equals(value.header(SCENE_HEADER))
      ?Codec.LIMIT:limit;
   if(!url.equals(value.request().url())||code!=200
      ||!"1".equals(value.header(HEADER))||body==null||body.contentLength()>allowed)
     throw new IOException("History unavailable: HTTP "+code);
   byte[] bytes;
   try{
     bytes=Network.read(body,allowed);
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

@Override public synchronized void close(){ requests.close();}
}
