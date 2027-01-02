package se.sandr.killcam;

import java.io.*;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import static java.nio.file.StandardOpenOption.*;
import net.runelite.client.util.Filepath;
import static java.nio.file.StandardCopyOption.*;
import java.util.*;
import static se.sandr.killcam.Codec.check;
import se.sandr.killcam.RecentDeaths.*;

@lombok.RequiredArgsConstructor
final class Library{
private final KillCamRuntime.PluginDirectory root;
static final int PREVIEWS=2*ReplayArchiveClient.PAGE_SIZE,WIDTH=58,HEIGHT=34;
private static final int RECORD=24+4*WIDTH*HEIGHT;
private int slot;

private Filepath previews() throws IOException{ return folder().joinSegment("previews-v1");}

Map<UUID,BufferedImage>readPreviews(){
 var images=new LinkedHashMap<UUID,BufferedImage>();
 var row=ByteBuffer.allocate(RECORD);
 long last=0;
 try(var in=input(previews())){
   for(int i=0;i<PREVIEWS;i++){
     in.readFully(row.array());
     if(in.readInt()!=Codec.checksum(row.array(),null,0)) continue;
     row.rewind();
     long time=row.getLong();
     if(time>=last){ last=time; slot=i+1;}
     var id=new UUID(row.getLong(),row.getLong());
     var image=new BufferedImage(WIDTH,HEIGHT,BufferedImage.TYPE_INT_RGB);
     row.asIntBuffer().get(((java.awt.image.DataBufferInt)image.getRaster().getDataBuffer()).getData());
     images.put(id,image);
   }
 } catch(IOException ignored){}
 return images;
}

void savePreview(UUID id,BufferedImage image){
 var row=ByteBuffer.allocate(RECORD);
 row.putLong(System.currentTimeMillis()).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
 row.asIntBuffer().put(image.getRGB(0,0,WIDTH,HEIGHT,null,0,WIDTH));
 try(var file=previews().openFileChannel(CREATE,WRITE)){
   file.position((slot++%PREVIEWS)*(RECORD+4L));
   var out=new DataOutputStream(java.nio.channels.Channels.newOutputStream(file));
   out.write(row.array()); out.writeInt(Codec.checksum(row.array(),null,0));
 } catch(IOException ignored){}
}

static final class Entry extends RecentDeaths.Identity{
 final String recorderName;
 final Delivery delivery;
 final boolean remote;
 final int total;
 boolean star,seen;
 boolean extended,edited;

 Entry(UUID id,long at,boolean pk,String name,String owner,Delivery state,int kind,int revision,int total){
   super(id,at,pk,name,kind,revision);
   recorderName=owner; delivery=state;
   remote=state==null;
   this.total=total;
 }

 boolean shareable(){
   return !recorderName.isEmpty() &&(delivery==Delivery.PRIVATE || delivery==Delivery.FAILED);
 }

 Death live(RecentDeaths recent,long now,byte[] base){
   Death d=recent.get(id,now);
   return d!=null&&!d.remote&&recorderName.equals(d.recorderName)&&d.receivedAt==receivedAt
      &&Arrays.equals(base,d.data)?d:null;
 }

 private RealViewPacket packet(Library store) throws IOException{
   check(remote,"Not a download");
   var parts=store.load(this);
   return RealViewPacket.saved(parts[0],parts[1],parts[2]);
 }

 Death replay(Library store) throws IOException{
   var packet=packet(store);
   var clip=validate(packet.publicClip());
   return packet.entry(id,clip,receivedAt,KillCamRuntime.now()+RecentDeaths.RETENTION_MS,true);
 }

 ReplayClip preview(Library store) throws IOException{
   if(!remote) return store.decode(this,false,false,true).clip;
   var packet=packet(store);
   return packet.preview(id,validate(packet.publicClip()));
 }

 private ReplayClip validate(ReplayClip clip) throws IOException{
   check(identifies(clip),"Wrong replay");
   clip.listedTotal=total;
   return clip;
 }
}

Entry save(Death d) throws IOException{
 check(d.remote==(d.delivery==null),"Wrong origin");
 var e=new Entry(d.id,d.receivedAt,d.pk,d.displayName,d.recorderName,d.delivery,
     d.kind,d.revision,d.ownTotal>=0?d.ownTotal:d.filterTotal);
 e.score=d.score; e.bank=d.bank;
 write(e,d.data,d.cameraTrack(),d.playbackScene());
 return e;
}

synchronized void updateOwnDelivery(Entry e,Delivery state) throws IOException{
 check(e.shareable(),"Not shareable");
 var updated=new Entry(e.id,e.receivedAt,e.pk,e.displayName,e.recorderName,state,e.kind,e.revision,e.total);
 updated.score=e.score;
 write(updated,load(e));
}

@lombok.RequiredArgsConstructor
static final class Recording{
 final ReplayClip clip;
 final byte[] base;
}

Recording decode(Entry e,boolean sharing,boolean camera,boolean scene) throws IOException{
 check(!e.remote &&(!sharing || e.shareable()),"Not a private recording");
 var parts=load(e);
 var base=parts[0];
 var clip=e.validate(Codec.decode(base));
 clip.score=e.score;
 check(!clip.publicTrack &&(!sharing || clip.isOwnRecording() && e.recorderName.equals(clip.name)),
     "Recording ownership changed");
 clip.playedFingerprint=Arrays.hashCode(base);
 if(scene) SavedInstances.restore(clip,base,parts[2]);
 if(camera) Timeline.attach(clip,parts[1],base);
 return new Recording(clip,base);
}

Filepath folder() throws IOException{
 var path=root.get().joinSegment("history-v1");
 path.createDirectories();
 return path;
}

private static Entry header(DataInputStream in,UUID id) throws IOException{
 int version=in.readInt();
 check(version>=0x48434d31&&version<=0x48434d33,"Unknown replay");
 long at=in.readLong();
 boolean pk=in.readBoolean();
 String player=in.readUTF(),owner=in.readUTF(),state=in.readUTF();
 check(at>0&&at<=Long.MAX_VALUE-ReplayNames.WEEK_MS&&ReplayNames.player(player)!=null
     &&(owner.isEmpty() || ReplayNames.player(owner)!=null),"Bad metadata");
 var entry=new Entry(id,at,pk,player,owner,state.isEmpty()?null:Delivery.valueOf(state),
     in.readInt(),in.readInt(),in.readInt());
 entry.edited=version==0x48434d33;
 if(version>=0x48434d32){
   if(entry.remote) entry.bank=in.readLong();
   else entry.score.gp=in.readLong();
   entry.score.hit=in.readInt();
 }
 return entry;
}

private static DataInputStream input(Filepath file) throws IOException{
 return new DataInputStream(new BufferedInputStream(file.openInputStream()));
}

private static Entry readEntry(Filepath dir,Filepath file,long now){
 String name=file.getFileName();
 if(!name.endsWith(".clip")) return null;
 try{
   UUID id=UUID.fromString(name.substring(0,name.length()-5));
   Entry e;
   try(var in=input(file)){ e=header(in,id);}
   if(e.edited&&e.delivery==Delivery.IMPORTED&&!dir.joinSegment(id+".cut").isFile()) return null;
   if(!e.edited&&!e.remote&&!e.pk&&e.delivery!=Delivery.IMPORTED)
     e.extended=dir.joinSegment(id+".extra").isFile();
   e.star=dir.joinSegment(id+".star").isFile();
   var seen=dir.joinSegment(id+".seen");
   e.seen=seen.isFile();
   if(!e.remote||e.star||e.receivedAt+ReplayNames.WEEK_MS>now) return e;
   file.deleteIfExists();
   seen.deleteIfExists();
 } catch(IllegalArgumentException|IOException ignored){
   // A damaged record must not hide intact recordings.
 }
 return null;
}

synchronized void delete(UUID id) throws IOException{
 var dir=folder();
 if(previews().isFile()) try(var file=previews().openFileChannel(READ,WRITE)){
   var key=ByteBuffer.allocate(16);
   for(long i=0;i<file.size();i+=RECORD+4){
     file.position(i+8);
     if(file.read(key.clear())==16&&key.getLong(0)==id.getMostSignificantBits()&&key.getLong(8)==id.getLeastSignificantBits())
       file.position(i).write(ByteBuffer.allocate(RECORD+4));
   }
 }
 for(String suffix:List.of(".extra",".cut",".seen",".star",".clip")) dir.joinSegment(id+suffix).deleteIfExists();
}

synchronized Entry find(UUID id) throws IOException{
 var dir=folder();
 var file=dir.joinSegment(id+".clip");
 return file.isFile()?readEntry(dir,file,System.currentTimeMillis()):null;
}

synchronized List<Entry>list(long now) throws IOException{
 var dir=folder();
 var entries=new ArrayList<Entry>();
 try(var stream=dir.walk(1)){
   for(var it=stream.iterator();it.hasNext();){
     var e=readEntry(dir,it.next(),now);
     if(e!=null) entries.add(e);
   }
 }
 return entries;
}

synchronized void mark(UUID id,String suffix,boolean on) throws IOException{
 var dir=folder();
 var marker=dir.joinSegment(id+suffix);
 if(!on) marker.deleteIfExists();
 else if(dir.joinSegment(id+".clip").isFile()) marker.write(new byte[0]);
}

Entry imported(UUID id,RealViewPacket packet) throws IOException{
 var c=packet.codeClip();
 var e=new Entry(id,System.currentTimeMillis(),c.pkVictim!=null,c.deceased(),"",Delivery.IMPORTED,c.kind,c.revision,0);
 e.score=c.score;
 write(e,packet.base,packet.companion,packet.scene);
 return e;
}

Entry edit(UUID id,RealViewPacket first,Delivery state) throws IOException{
 var c=first.codeClip();
 var e=new Entry(id,System.currentTimeMillis(),false,c.name,state==Delivery.IMPORTED?"":c.name,state,c.kind,c.revision,0);
 e.edited=true;
 write(e,first.base,first.companion,first.scene);
 return e;
}

private synchronized void write(Entry e,byte[]... parts) throws IOException{
 var dir=folder();
 var temp=dir.createTempFile("replay",".tmp");
 var file=dir.joinSegment(e.id+".clip");
 try{
   try(var out=new DataOutputStream(new BufferedOutputStream(temp.openOutputStream()))){
     long gp=e.remote?e.bank:e.score.gp;
     boolean scores=e.edited||gp>=0||e.score.hit>=0||e.delivery==Delivery.IMPORTED;
     out.writeInt(e.edited?0x48434d33:scores?0x48434d32:0x48434d31);
     out.writeLong(e.receivedAt); out.writeBoolean(e.pk);
     out.writeUTF(e.displayName); out.writeUTF(e.recorderName);
     out.writeUTF(e.remote?"":e.delivery.name()); out.writeInt(e.kind);
     out.writeInt(e.revision); out.writeInt(e.total);
     if(scores){
       out.writeLong(gp); out.writeInt(e.score.hit);
     }
     for(byte[] bytes:parts){
       out.writeInt(bytes==null?0:bytes.length);
       if(bytes!=null) out.write(bytes);
     }
   }
   try{
     temp.moveTo(file,ATOMIC_MOVE,REPLACE_EXISTING);
   } catch(java.nio.file.AtomicMoveNotSupportedException unavailable){
     temp.moveTo(file,REPLACE_EXISTING);
   }
 } finally{
   temp.deleteIfExists();
 }
}

private static byte[] read(DataInputStream in,int bound) throws IOException{
 int length=in.readInt();
 check(length>=0&&length<=bound,"Invalid replay size");
 if(length==0) return null;
 byte[] bytes=new byte[length];
 in.readFully(bytes);
 return bytes;
}

private synchronized byte[][] load(Entry e) throws IOException{
 try(var in=input(folder().joinSegment(e.id+".clip"))){
   Entry h=header(in,e.id);
   check(e.receivedAt==h.receivedAt&&e.delivery==h.delivery&&e.recorderName.equals(h.recorderName)
      &&e.revision==h.revision&&e.total==h.total&&e.pk==h.pk
      &&e.displayName.equals(h.displayName)&&e.kind==h.kind,"Replay changed");
   byte[] base=read(in,Codec.LOCAL_LIMIT);
   check(base!=null&&base.length>=2,"Missing replay");
   return new byte[][]{base,read(in,Timeline.MAX_FILE),read(in,SavedInstances.LIMIT)};
 } catch(IllegalArgumentException invalid){
   throw new IOException(invalid);
 }
}
}
