package se.sandr.killcam;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static se.sandr.killcam.ReplayCodec.*;
import static se.sandr.killcam.RecentDeaths.playerKey;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.regex.Pattern;

final class ReplayNames{
 static final byte PRIVATE=17,SHARED=18;
 static final String HEADER="HCW-Actor-Names",WEEK="7d";
 static final long WEEK_MS=java.util.concurrent.TimeUnit.DAYS.toMillis(7);
 static final int MAX=64;
 private static final Pattern NAME=Pattern.compile("[a-zA-Z0-9 _-]{1,12}");
 private final Map<Integer,String>labels=new TreeMap<>();
 private final Map<Integer,Integer>combat=new HashMap<>();

 static String player(String value){
   if(value==null) return null;
   String label=value.replace('\u00a0',' ').strip();
   return valid(label) ? label : null;
 }

 static boolean valid(String value){ return NAME.matcher(value).matches(); }
 boolean empty(){ return labels.isEmpty(); }
 String get(int key){ return labels.get(key); }
 int combat(int key){ return combat.getOrDefault(key,0); }
 void remember(int key,String name){ remember(key,name,0); }

 void remember(int key,String name,int level){
   if(key<0 || key>65535) return;
   boolean measured=level>=3 && level<=126;
   String prior=get(key);
   if(prior==null ? labels.size()>=MAX : !measured || combat.containsKey(key)) return;
   name=player(name);
   if(name==null || prior!=null && !name.equals(prior)) return;
   if(prior==null) labels.put(key,name);
   if(measured) combat.put(key,level);
 }

 int uniqueSlot(String name){
   String player=name==null ? "" : playerKey(name);
   if(player.isEmpty()) return -1;
   int slot=-1;
   for(var entry : labels.entrySet()){
     if(!player.equals(playerKey(entry.getValue()))) continue;
     if(slot!=-1) return -1;
     slot=entry.getKey();
   }
   return slot;
 }

 byte[] combatBlock(byte[] named){
   if(combat.isEmpty() || named[0]!=SHARED && named[0]!=PRIVATE) return EMPTY;
   byte[] result=new byte[1+labels.size()];
   result[0]=(byte)(128|labels.size());
   int index=1;
   for(int id : labels.keySet()) result[index++]=(byte)combat(id);
   return result;
 }

 void readCombat(ByteBuffer in) throws IOException{
   if(!in.hasRemaining() || in.get(in.position())>=0) return;
   int count=in.get()&127;
   check(count>0 && count==labels.size() && in.remaining()>=count,"Unmatched player levels");
   for(int id : labels.keySet()){
     int level=ubyte(in);
     if(level==0) continue;
     check(level>=3 && level<=126,"Invalid player combat level");
     combat.put(id,level);
   }
   check(!combat.isEmpty(),"Empty combat levels");
 }

 int bytes(){
   int total=2;
   for(String value : labels.values()) total+=3+value.length();
   return total;
 }

 private byte[] wrap(byte[] events,byte type){
   var out=ByteBuffer.allocate(events.length+bytes()).put(type).put((byte) labels.size());
   labels.forEach((key,name) -> out.putShort(key.shortValue()).put((byte) name.length()).put(name.getBytes(US_ASCII)));
   return out.put(events).array();
 }

 byte[] local(byte[] events,int limit){
   return empty() || events.length+bytes()>limit ? events : wrap(events,PRIVATE);
 }

 static ReplayNames fighters(ReplayClip source,Map<String,Integer>slots){
   var selected=new ReplayNames();
   if(!slots.isEmpty()) source.combatants.forEach((key,fighter) ->{
     Integer slot=slots.get(fighter);
     if(slot!=null) selected.remember(slot,source.names.get(key),source.names.combat(key));
   });
   return selected;
 }

 // Both labels and combat levels follow the final validated roster.
 byte[] share(BitSet players,byte[] payload,int limit) throws IOException{
   check(baseTrack(payload[0]),"Expected filtered public track");
   labels.keySet().removeIf(id -> !players.get(id));
   combat.keySet().retainAll(labels.keySet());
   check(payload.length+bytes()<=limit,"Name table exceeds replay budget");
   return wrap(payload,SHARED);
 }

 private void readTable(ByteBuffer in) throws IOException{
   boolean shared=in.get()==SHARED;
   int count=ubyte(in);
   check(shared ? count<=ReplayCrowd.PLAYER_LIMIT && in.limit()<=LOCAL_LIMIT : count>0 && count<=MAX,
       "Invalid actor count");
   for(int i=0; i<count; i++){
     check(in.remaining()>=3,"Missing actor");
     int key=ushort(in),size=ubyte(in);
     check(size>0 && size<=12 && in.remaining()>=size,"Invalid actor length");
     var name=ascii(in,size);
     check(name.equals(player(name)) && labels.put(key,name)==null,"Invalid actor label");
   }
 }

 static ReplayClip read(ByteBuffer in,ReplayPrecision columns) throws IOException{
   var clip=new ReplayClip();
   byte tag=in.get(in.position());
   boolean shared=tag==SHARED,named=shared || tag==PRIVATE;
   if(named){
     (shared ? clip.sharedNames : clip.names).readTable(in);
     check(in.remaining()>=2 && baseTrack(in.get(in.position())),"Invalid nested replay");
   }
   readEvents(in,columns,clip);
   if(shared){
     var players=new BitSet();
     check(clip.publicTrack && validRelayPayload(clip,players),"Invalid shared replay");
     for(int id : clip.sharedNames.labels.keySet()) check(players.get(id),"Unmatched actor label");
   } else if(named) check(!clip.publicTrack,"Unexpected public track");
   return clip;
 }
}
