package se.sandr.killcam;

import java.util.*;
import java.io.IOException;
import java.util.function.Predicate;

final class RecentDeaths{
 static final long RETENTION_MS=3_600_000,MAX_CLIP_DELAY_MS=90_000;
 enum Delivery{ LOCAL,PRIVATE,SENDING,SENT,FAILED,UNCONFIRMED }

 static String playerKey(String name){
   return name.replace('\u00a0',' ').replace('_',' ').strip().toLowerCase(Locale.ROOT);
 }

 static class Identity{
   final UUID id;
   final long receivedAt;
   final boolean pk;
   final String displayName,player;
   final int kind,revision;

   Identity(UUID id,long at,boolean pk,String name,int kind,int revision){
     this.id=id;
     receivedAt=at;
     this.pk=pk;
     displayName=name;
     player=playerKey(name);
     this.kind=kind;
     this.revision=revision;
   }

   boolean near(Identity other){
     return player.equals(other.player) && Math.abs(receivedAt-other.receivedAt)<=MAX_CLIP_DELAY_MS;
   }

   boolean identifies(ReplayClip clip){
     return kind==clip.kind && revision==clip.revision && pk==(clip.pkVictim!=null)
         && player.equals(playerKey(clip.deceased()));
   }
 }

 static final class Death extends Identity{
   final byte[] data;
   final int marker,ownTotal;
   final long expiresAt,recordedAt;
   final ReplayStats stats;
   final boolean fromRelay;
   final String ownerName,pkKiller,opponent;
   private byte[] remotePov,planes;
   byte[] localPov;
   boolean cacheQueued,pairedPreview;
   volatile int filterTotal;
   volatile boolean visible,opponentChecked;
   volatile String broadcastOpponent;
   volatile Death shared;
   volatile ReplayUpload upload;
   volatile Delivery delivery;
   ReplayArchiveClient.Entry archiveSelection;

   Death(UUID id,ReplayClip clip,RealViewPacket packet,long at,long expires,boolean visible){
     this(id,clip,packet.base,at,expires,visible,false);
     if(!fromRelay) throw new IllegalArgumentException();
     remotePov=packet.companion;
     planes=packet.scene;
   }

   Death(UUID id,ReplayClip clip,byte[] base,long at,long expires,boolean visible,boolean save){
     super(id,at,clip.pkVictim!=null,clip.deceased(),clip.kind,clip.revision);
     data=base;
     expiresAt=expires;
     recordedAt=clip.recordedAt;
     this.visible=visible;
     fromRelay=clip.fromRelay;
     marker=clip.eventTime();
     stats=ReplayStats.forClip(clip);
     filterTotal=!pk && stats!=null && stats.total>0 ? stats.total : clip.archiveTotalLevel;
     ownTotal=save && clip.isOwnRecording() ? clip.archiveTotalLevel : -1;
     ownerName=ownTotal<0 ? "" : clip.name;
     delivery=fromRelay ? null : clip.unconfirmed ? Delivery.UNCONFIRMED : ownTotal<0 ? Delivery.LOCAL : Delivery.PRIVATE;
     if(!fromRelay) planes=SavedInstances.encode(clip,base);
     pkKiller=pk ? playerKey(clip.name) : null;
     opponent=clip.sharedNames.get(0);
     if(!fromRelay && !pk) broadcastOpponent=ReplayNames.player(clip.killer);
   }

   byte[] playbackPov(){ return fromRelay ? remotePov : localPov; }
   byte[] playbackScene(){ return planes; }

   ReplayClip playback() throws IOException{
     var clip=ReplayCodec.decode(data);
     clip.playedId=id;
     PovTrack.attach(clip,playbackPov(),data);
     clip.fromRelay=fromRelay;
     if(fromRelay) SavedInstances.restoreShared(clip,data,planes);
     else SavedInstances.restore(clip,data,planes);
     clip.stats=stats;
     return clip;
   }

   void confirmOpponent(String name){
     String valid=ReplayNames.player(name);
     if(opponentChecked &&(broadcastOpponent==null || valid==null
         || !playerKey(broadcastOpponent).equals(playerKey(valid)))) valid=null;
     broadcastOpponent=valid;
     opponentChecked=true;
   }

   boolean matches(String name,long at){
     return player.equals(playerKey(name)) && receivedAt>=at-15_000 && receivedAt<=at+MAX_CLIP_DELAY_MS;
   }

   int size(){
     var pov=playbackPov();
     return data.length+(pov==null ? 0 : pov.length)+(planes==null ? 0 : planes.length);
   }
 }

 private final Deque<Death>rows=new ArrayDeque<>();
 private boolean closed;

 synchronized boolean remember(Death d){
   if(closed) return false;
   rows.removeIf(old -> old.id.equals(d.id));
   rows.addFirst(d);
   int size=rows.stream().mapToInt(Death::size).sum();
   while(rows.size()>64 || size>16<<20) size-=rows.removeLast().size();
   return d.visible;
 }

 synchronized void clear(){ rows.clear(); }
 synchronized void close(){ closed=true; clear(); }
 synchronized void expire(long now){ rows.removeIf(d -> d.expiresAt<=now); }
 synchronized boolean available(){ return rows.stream().anyMatch(d -> d.visible); }

 synchronized List<Death>visibleDeaths(long now){
   expire(now);
   var list=new ArrayList<>(rows);
   list.removeIf(d -> !d.visible);
   return list;
 }

 synchronized Death get(UUID id,long now){
   for(Death d : rows) if(d.id.equals(id) && d.expiresAt>now) return d;
   return null;
 }

 Death latest(String name,int revision,long now,Predicate<Death>allowed){
   for(Death d : visibleDeaths(now))
     if(d.revision==revision &&(name==null || d.player.equals(playerKey(name))) && allowed.test(d)) return d;
   return null;
 }

 Death find(String name,long at,int revision,long now){
   var candidates=visibleDeaths(now);
   candidates.removeIf(d -> d.revision!=revision || !d.matches(name,at));
   if(candidates.stream().anyMatch(d -> !d.pk)) candidates.removeIf(d -> d.pk);
   return candidates.size()==1 ? candidates.get(0) : null;
 }

 void applyNotice(Death copy,long now){
   if(copy==null || copy.pk) return;
   Death d=get(copy.id,now);
   if(d!=null && d!=copy && d.opponentChecked && d.marker==copy.marker && d.revision==copy.revision
       && !d.pk && d.near(copy)) copy.confirmOpponent(d.broadcastOpponent);
 }
}
