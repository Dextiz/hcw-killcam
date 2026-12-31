package se.sandr.killcam;

import static se.sandr.killcam.ReplayCodec.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;
import lombok.*;

final class ReplayLevels{
 static final int COUNT=24,PRAYER=12;
 @AllArgsConstructor
 @EqualsAndHashCode
 static final class State{
   final byte[] levels;
   final int total;
   int base(int i){ return levels[2*i]&255; }
   int current(int i){ return levels[2*i+1]&255; }

   State withVitals(int hp,int max,int[] orb){
     if(hp<0 || hp>255) hp=current(1);
     if(max<1 || max>99) max=base(1);
     boolean prayer=orb!=null &&(orb[2]!=current(PRAYER) || orb[3]!=base(PRAYER));
     if(!prayer && hp==current(1) && max==base(1)) return this;
     byte[] values=levels.clone();
     values[2]=(byte)max;
     values[3]=(byte)hp;
     if(prayer){
       values[2*PRAYER]=(byte)orb[3];
       values[2*PRAYER+1]=(byte)orb[2];
     }
     return new State(values,total);
   }
 }

 @AllArgsConstructor
 static final class Sample{
   final int time;
   final State state;

   boolean usePrayerOrb(PovTrack.Row vital){
     return PovTrack.validOrb(vital,2)
         &&(vital.t>time || state.base(PRAYER)<1 || state.base(PRAYER)>99);
   }
 }
 private final ReplayClip.Track<Sample>samples=new ReplayClip.Track<>(s -> s.time);

 void observe(int time,State state){
   if(state==null) return;
   if(!samples.isEmpty() && samples.lastTime()==time) samples.remove(samples.size()-1);
   if(samples.isEmpty() || !state.equals(samples.last().state)) samples.add(new Sample(time,state));
 }

 State at(int time){
   var sample=atSample(time);
   return sample==null ? null : sample.state;
 }

 Sample atSample(int time){ return samples.atOrBefore(time); }

 boolean empty(){ return samples.isEmpty(); }

 byte[] encode(){ return encode(samples); }

 byte[] snapshot(int time){
   State state=at(time);
   return state==null ? EMPTY : encode(List.of(new Sample(time,state)));
 }

 private static byte[] encode(List<Sample>samples){
   if(samples.isEmpty()) return EMPTY;
   var out=ByteBuffer.allocate(samples.size()*(7+COUNT*2));
   State before=null;
   for(Sample sample : samples){
     State s=sample.state;
     int mask=0;
     for(int i=0;i<COUNT;i++)
       if(before==null || s.base(i)!=before.base(i) || s.current(i)!=before.current(i)) mask|=1<<i;
     putPair(out,sample.time,s.total);
     out.put((byte)(mask>>16)).putShort((short)mask);
     for(int i=0;i<COUNT;i++) if((mask&(1<<i))!=0) out.put(s.levels,i*2,2);
     before=s;
   }
   return written(out);
 }

 void read(ByteBuffer input,int start,int end) throws IOException{
   State previous=null;
   int last=start-1;
   while(input.hasRemaining()){
     check(input.remaining()>=7 && samples.size()<ReplayClip.MAX_FRAMES,"Invalid skill block");
     int time=ushort(input),total=ushort(input);
     int mask=ubyte(input)<<16|ushort(input);
     if(time<=last || time>end || total<1 || total>3000 ||(previous==null && mask!=0xffffff)
         || input.remaining()<2*Integer.bitCount(mask)) throw new IOException("Invalid skill change");
     byte[] values=previous==null ? new byte[COUNT*2] : previous.levels.clone();
     for(int i=0;i<COUNT;i++) if((mask&(1<<i))!=0){
       input.get(values,i*2,2);
       check(values[2*i]>=1 && values[2*i]<=99,"Invalid skill level");
     }
     previous=new State(values,total);
     samples.add(new Sample(time,previous));
     last=time;
   }
 }
}
