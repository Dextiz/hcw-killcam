package se.sandr.killcam;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static se.sandr.killcam.Codec.check;
import net.runelite.client.util.Filepath;
import okhttp3.*;

@lombok.RequiredArgsConstructor
final class Group{
private final OkHttpClient http;
private final HttpUrl endpoint;
private final Library store;
final String player,profile;
private final Engine.Listener listener;
private final ScheduledThreadPoolExecutor io;
final List<Group> rooms;
private final int slot;
volatile String title="Group";

Group(OkHttpClient http,HttpUrl endpoint,Library store,String player,String profile,Engine.Listener listener){
 this(http,endpoint,store,player,profile,listener,new ScheduledThreadPoolExecutor(1,Engine.daemon("hcw-group")),new CopyOnWriteArrayList<>(),0);
 rooms.add(this);
}

private Group extra(){
 return new Group(http,endpoint,store,player,profile,listener,io,rooms,rooms.size());
}

@Override public String toString(){ return title;}

private Filepath path() throws IOException{
 String key=profile+player+(slot==0?"":":"+slot);
 return store.folder().joinSegment(UUID.nameUUIDFromBytes(key.getBytes(UTF_8))+".group");
}

Group vacant(){
 for(var room:rooms) if(!room.joined()) return room;
 var room=extra();
 rooms.add(room);
 return room;
}
private final Properties config=new Properties();
private volatile String member="";
volatile Object membership=new Object();
private Filepath file;
volatile boolean notifications;
volatile long version;
volatile int mask;
private String last;
private String[][] page;
private boolean loaded;
volatile boolean ready;

void start(){
 io.scheduleWithFixedDelay(()->{
   if(!ready) try{
     for(var room=rooms.get(rooms.size()-1);;){
       room.load();
       var next=extra();
       if(!next.path().isFile()) break;
       rooms.add(next);
       room=next;
     }
     ready=true;
     listener.historyChanged();
   }catch(IOException ignored){ return;}
   for(var room:rooms) try{
     if(room.joined()) room.command("state","");
   }catch(IOException|RuntimeException ignored){}
 },0,30,TimeUnit.SECONDS);
}

void close(){ io.shutdownNow(); page=null;}

boolean joined(){ return !member.isEmpty()&&!io.isShutdown();}

private synchronized void save(){
 config.setProperty("notify",String.valueOf(notifications));
 try(var out=file.openOutputStream()){ config.store(out,null);}
 catch(IOException failure){ listener.notice("Could not save group settings.");}
}

void notifications(boolean enabled){
 notifications=enabled;
 io.execute(this::save);
}

UUID id(String seq){ return UUID.nameUUIDFromBytes((member+"/"+seq).getBytes(UTF_8));}
boolean star(String seq){ return config.containsKey(id(seq).toString());}
void star(String seq,boolean on){
 String key=id(seq).toString();
 if(on) config.setProperty(key,"1");
 else config.remove(key);
 io.execute(this::save);
}

private void changed(){ version++; listener.historyChanged();}

private void clear(){
 membership=new Object();
 member="";
 mask=0; last=null;
 config.clear(); notifications=true;
 save();
 changed();
}

synchronized byte[] request(String cmd,byte[] body) throws IOException{
 var call=new Request.Builder().url(endpoint).header("HCKC-Group",cmd)
     .header("HCKC-Member",member).post(Network.guarded(()->!io.isShutdown(),body));
 try(var r=http.newCall(call.build()).execute()){
   if(r.code()==403&&joined()&&cmd.startsWith("state")) clear();
   check(r.isSuccessful()&&r.body()!=null,"Group request failed");
   int limit=cmd.startsWith("get ")?RealViewPacket.MAX_PACKET:65536;
   var data=Network.read(r.body(),limit);
   check(!io.isShutdown(),"Session ended");
   check(data.length<=limit,"Group response too large");
   return data;
 }
}

private void load() throws IOException{
 if(!loaded){
   file=path();
   if(file.isFile()) try(var in=file.openInputStream()){ config.load(in);}
   member=config.getProperty("member","");
   notifications=Boolean.parseBoolean(config.getProperty("notify","true"));
   title=config.getProperty("title","Group "+(slot+1));
   loaded=true;
 }
}

synchronized String[][] command(String cmd,String body) throws IOException{
 // A failed command must refresh the panel on the next successful poll.
 var previous=page;
 page=null;
 load();
 if(!joined()){
   if(cmd.startsWith("state")) return new String[0][];
   check(cmd.equals("create")||cmd.startsWith("join "),"Join a group first");
   String token=new String(request(cmd,(player+(cmd.equals("create")?"\n"+body:"")).getBytes(UTF_8)),UTF_8);
   check(token.matches("[A-Z2-9]{12}\\.[A-Z2-9]{32}"),"Invalid membership");
   title="Group "+(slot+1);
   member=token;
   membership=new Object();
   config.setProperty("member",member);
   save();
   cmd="state";
 } else if(!cmd.startsWith("state")){
   request(cmd,body.getBytes(UTF_8));
   if(cmd.equals("leave")||cmd.equals("close")){
     clear();
     return new String[0][];
   }
   cmd="state";
 }
 var rows=new String(request(cmd,new byte[0]),UTF_8).lines().map(s->s.split("\\t",-1)).toArray(String[][]::new);
 check(rows.length>0&&rows[0].length==7&&rows[0][0].matches("[A-Za-z0-9 _-]{1,28}"),"Bad group");
 var info=rows[0];
 if(!title.equals(info[0])){ title=info[0]; config.setProperty("title",title); save();}
 check(info[2].matches("[01]")&&info[4].matches("[01]")&&info[5].matches("[01]")
    &&info[3].matches("[0-9]{1,3}")&&info[6].matches("[0-9]{1,3}"),"Bad group rules");
 String newest="";
 for(int i=1;i<rows.length;i++){
   var r=rows[i];
   boolean clip=r[0].equals("D");
   check(r.length==(clip?6:3)&&r[1].matches("[A-Za-z0-9]+")&&ReplayNames.player(r[2])!=null,"Bad group entry");
   if(clip) check(r[1].matches("[0-9]+")&&r[3].matches("[1-9][0-9]{0,14}")&&r[4].matches("[1248]")
      &&r[5].matches("16|32|64|128"),"Bad group replay");
   if(clip&&newest.isEmpty()) newest=r[1];
 }
 int mine=Integer.parseInt(info[6]);
 mask=mine<256&&info[4].equals("0")?Integer.parseInt(info[3]) & mine:0;
 page=cmd.equals("state")?rows:previous;
 if(!Arrays.deepEquals(page,previous)){
   if(last!=null&&!newest.equals(last)&&!newest.isEmpty()&&notifications) listener.notice("New replay in "+title+".");
   last=newest;
   changed();
 }
 return rows;
}

synchronized Library.Entry download(String seq) throws IOException{
 var id=id(seq);
 var existing=store.find(id);
 if(existing!=null) return existing;
 var packet=RealViewPacket.readGroup(request("get "+seq,new byte[0]));
 check(joined(),"Group unavailable");
 return store.imported(id,packet);
}

void send(Library.Entry entry,ReplayClip clip){
 int type=clip.normalWorld&&clip.kind==ReplayDetails.HCW?1:clip.kind*2;
 int reason=clip.minigame?64:clip.killer!=null||!clip.combatants.isEmpty()?32 :
     clip.frames.stream().anyMatch(f->f.state.npc!=null)?16:128;
 int need=type|reason;
 Object joinedAtDeath=membership;
 if(!joined()||(clip.groups.getOrDefault(joinedAtDeath,0) & mask & need)!=need
    ||clip.test||clip.pkVictim!=null||clip.unconfirmed||!entry.player.equals(player)) return;
 long at=System.currentTimeMillis()-(KillCamRuntime.now()-clip.recordedAt);
 Runnable upload=new Runnable(){
   int tries;
   boolean eligible(){ return membership==joinedAtDeath&&(mask & need)==need;}
   public void run(){
     try{
       if(!eligible()) return;
       var saved=store.find(entry.id);
       if(saved==null||saved.remote||saved.edited||saved.delivery==RecentDeaths.Delivery.IMPORTED
          ||saved.receivedAt!=entry.receivedAt||!saved.player.equals(player)) return;
       var copy=store.decode(saved,false,true,true).clip;
       copy.bank=null;
       byte[] body=RealViewPacket.block(copy,true);
       synchronized(Group.this){
         command("state","");
         if(!eligible()) return;
         request("put "+entry.id+" "+at+" "+type+" "+reason,body);
       }
       changed();
     }catch(IOException|RuntimeException error){
       if(!joined()||membership!=joinedAtDeath) return;
       if(tries++<2) io.schedule(this,10,TimeUnit.SECONDS);
       else listener.notice("Group upload failed. Replay saved in Local.");
     }
   }
 };
 try{ io.execute(upload);}catch(RejectedExecutionException stopped){}
}
}
