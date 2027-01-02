package se.sandr.killcam;

import com.google.common.primitives.Bytes;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import okhttp3.*;
import static se.sandr.killcam.Codec.check;

final class Network{
static final MediaType BINARY=MediaType.parse("application/octet-stream");
interface Payload{ void write(okio.BufferedSink out) throws IOException;}

static RequestBody guarded(BooleanSupplier valid,byte[] bytes) throws IOException{
 return guarded(valid,bytes.length,out->out.write(bytes));
}

// Recheck every attempt, including a retry after the session changed.
static RequestBody guarded(BooleanSupplier valid,long size,Payload payload) throws IOException{
 check(valid.getAsBoolean(),"Session ended");
 return new RequestBody(){
   public MediaType contentType(){ return BINARY;}
   public long contentLength(){ return size;}
   public void writeTo(okio.BufferedSink out) throws IOException{
     check(valid.getAsBoolean(),"Session ended");
     payload.write(out);
   }
 };
}

static OkHttpClient.Builder direct(OkHttpClient http){
 return http.newBuilder().cookieJar(CookieJar.NO_COOKIES)
     .followRedirects(false).followSslRedirects(false);
}

static OkHttpClient timed(OkHttpClient http,int seconds){
 return direct(http).callTimeout(seconds,TimeUnit.SECONDS).build();
}

static boolean temporary(int status){
 return status==0 || status==408 || status==429 || status>=500 && status<600;
}

static int retryAfterMillis(Response response){
 String seconds=response.header("Retry-After","0");
 return seconds.matches("[0-9]{1,6}")?Integer.parseInt(seconds)*1000:-1;
}

interface Read<T>{
 T value(Response response) throws IOException;
}

static<T>CompletableFuture<T>response(Call call,Read<T>read){
 return response(call,read,Function.identity());
}

static<T>CompletableFuture<T>response(Call call,Read<T>read,
   Function<IOException,IOException>transportError){
 var result=new CompletableFuture<T>();
 var receiver=new Callback(){
   @Override public void onFailure(Call failed,IOException error){
     result.completeExceptionally(transportError.apply(error));
   }

   @Override public void onResponse(Call received,Response response){
     T value;
     try(response){
       value=read.value(response);
     } catch(IOException|RuntimeException error){
       result.completeExceptionally(error);
       return;
     }
     result.complete(value);
   }
 };
 try{ call.enqueue(receiver);}
 catch(RejectedExecutionException stopped){ receiver.onFailure(call,new IOException(stopped));}
 return result;
}

static byte[] read(ResponseBody body,int limit) throws IOException{
 var source=body.source();
 long size=body.contentLength();
 if(size>=64*1024&&size<=limit){
   var stream=body.byteStream();
   var bytes=new byte[(int)size];
   int read=stream.readNBytes(bytes,0,bytes.length);
   if(read<bytes.length) return Arrays.copyOf(bytes,read);
   return source.exhausted()?bytes:Bytes.concat(bytes,stream.readNBytes(limit+1-read));
 }
 long boundary=limit+1L;
 return source.request(boundary)?source.readByteArray(boundary):source.readByteArray();
}

static<T>T json(Response response,long limit,Function<Reader,T>parse) throws IOException{
 var body=response.body();
 return response.isSuccessful()&&body!=null&&body.contentLength()<=limit
    &&!body.source().request(limit+1)?parse.apply(body.charStream()):null;
}

static final class Scope{
 private final Set<Call>calls=new HashSet<>();
 private boolean closed;

 synchronized<T>CompletableFuture<T>request(Call call,Read<T>read,
     Function<IOException,IOException>transportError){
   if(closed) return CompletableFuture.failedFuture(disconnected());
   calls.add(call);
   return response(call,read,transportError).handle((value,error)->{
     synchronized(Scope.this){ if(!calls.remove(call)) throw new CompletionException(disconnected());}
     if(error!=null) throw new CompletionException(error);
     return value;
   });
 }

 synchronized void cancel(){
   var active=calls.toArray(Call[]::new);
   calls.clear();
   for(var call:active) call.cancel();
 }

 synchronized void close(){
   closed=true;
   cancel();
 }

 private static IOException disconnected(){ return new IOException("History disconnected");}
}
}
