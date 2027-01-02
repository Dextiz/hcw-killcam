package se.sandr.killcam;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.CRC32;
import static java.lang.Math.*;
import static se.sandr.killcam.Instance.*;

/** Optional frame 5. Only the terrain changes in transit. Decode before normal scene validation. */
final class TerrainWire{
private static final int HCR3=0x48435233,HCT1=0x48435431;
private static final int CELLS=GRID*GRID,BRIDGES=SIDE*SIDE/8;
private static final int SCENE=SavedInstances.LIMIT;
private static final int[] ORDER={16,17,18,0,8,7,9,6,10,5,11,4,12,3,13,2,14,1,15};
private TerrainWire(){}

private static void require(boolean valid) throws IOException{
 if(!valid) throw new IOException("Invalid terrain transport");
}

private static int offset(byte[] data) throws IOException{
 require(data.length>=30&&data.length<=RealViewPacket.MAX_PACKET);
 ByteBuffer header=ByteBuffer.wrap(data);
 require(header.getInt()==HCT1);
 int base=header.getInt(),pov=header.getInt(),start=24+base+pov;
 require(base>=2&&base<=Codec.LOCAL_LIMIT&&pov>=0&&pov<=Timeline.MAX_FILE&&start+5<data.length
    &&data.length-start<=SCENE&&data[start]==4);
 return start+5;
}

static byte[] decode(byte[] candidate) throws IOException{
 try{
   int start=offset(candidate);
   Header header=new Header(candidate,start);
   var raw=Codec.inflate(ByteBuffer.wrap(candidate).position(header.next),SCENE-256,true);
   restoreHeights(raw);
   byte[] wire=header.restore(candidate,raw.array(),raw.limit());
   require(wire.length>candidate.length);
   ByteBuffer h=ByteBuffer.wrap(wire);
   h.putInt(HCR3);
   int base=h.getInt(),pov=h.getInt();
   crc(wire,24,base,h.getInt());
   crc(wire,24+base,pov,h.getInt());
   crc(wire,start-5,wire.length-start+5,h.getInt());
   return wire;
 } catch(RuntimeException invalid){
   throw new IOException("Malformed terrain transport",invalid);
 }
}

private static void crc(byte[] data,int start,int length,int expected) throws IOException{
 CRC32 crc=new CRC32();
 crc.update(data,start,length);
 require((int)crc.getValue()==expected);
}

private static int prediction(int[] grid,int k){
 int a=k%GRID==0?0:grid[k-1];
 if(k<GRID) return a;
 int b=grid[k-GRID];
 if(k%GRID==0) return b;
 int g=a+b-grid[k-GRID-1];
 return max(min(a,b),min(max(a,b),g));
}

// Rotate rather than divide by eight. This also preserves unknown heights
// and data with nonzero low bits.
private static int restoreRotation(int n){
 int u=n&65535;
 return (short)((u>>>13)|(u<<3));
}

private static void restoreHeights(ByteBuffer b) throws IOException{
 var raw=b.array();
 int count=Integer.bitCount(b.get()&255);
 int[] previous=new int[CELLS],current=new int[CELLS];
 for(int map=0;map<count;map++){
   int code=b.get()&255,bridges=b.getShort();
   require((code&127)==29&&bridges>=-1&&bridges<=BRIDGES);
   b.position(b.position()+max(0,bridges));
   Arrays.fill(previous,0);
   for(int plane=0;plane<4;plane++){
     if(code<128) b.position(b.position()+4*COUNT);
     int emitted=b.get();
     if(emitted==0) continue;
     require(emitted==1&&b.remaining()>=2*CELLS);
     int p=b.position();
     for(int k=0;k<CELLS;k++){
       int residual=(raw[p+k]&255)|(raw[p+CELLS+k]<<8);
       current[k]=(short)(prediction(current,k)+restoreRotation(residual));
       previous[k]=(short)(current[k]+previous[k]);
     }
     for(int k=0;k<CELLS;k++) b.putShort((short)previous[k]);
   }
 }
 int drops=b.getShort()&65535;
 require(drops<=4096&&b.remaining()==drops*14);
}

// Preserve a single dynamic DEFLATE block header. The bit lengths select
// the original canonical codes. The receiver never invokes Deflater.
private static final class Codes{
 final int[] widths,bits;
 Codes(int[] lengths) throws IOException{
   widths=lengths;
   bits=new int[widths.length];
   int code=0;
   for(int n=1;n<=15;n++){
     code<<=1;
     for(int i=0;i<widths.length;i++) if(widths[i]==n){
       require(code<(1<<n));
       bits[i]=Integer.reverse(code++)>>>(32-n);
     }
   }
 }

 int read(Bits data) throws IOException{
   int v=0;
   for(int n=1;n<=7;n++){
     v|=data.take(1)<<(n-1);
     for(int i=0;i<widths.length;i++) if(widths[i]==n&&bits[i]==v) return i;
   }
   throw new IOException("Invalid code length");
 }

 void write(Bits out,int symbol) throws IOException{
   require(symbol<widths.length&&widths[symbol]!=0);
   out.put(bits[symbol],widths[symbol]);
 }
}

private static final class Bits{
 final byte[] data;
 int at;
 Bits(byte[] data,int at){
   this.data=data; this.at=at;
 }
 int take(int n) throws IOException{
   require(at+n<=data.length*8);
   int result=0;
   for(int i=0;i<n;i++,at++) result|=((data[at>>>3]>>>(at&7))&1)<<i;
   return result;
 }
 void put(int value,int n) throws IOException{
   require(at+n<=data.length*8);
   for(int left=n;left>0;){
     int shift=at&7,take=min(left,8-shift);
     data[at>>>3]|=(byte)((value&((1<<take)-1))<<shift);
     at+=take;
     left-=take;
     value>>>=take;
   }
 }
}

private static final class Header{
 final int start,end,next;
 final Codes literal,distance;
 Header(byte[] data,int start) throws IOException{
   this.start=start;
   Bits in=new Bits(data,start*8);
   require(in.take(3)==5);
   int literals=in.take(5)+257,distances=in.take(5)+1,count=in.take(4)+4;
   require(literals<=286&&distances<=30);
   int[] lengths=new int[19];
   for(int i=0;i<count;i++) lengths[ORDER[i]]=in.take(3);
   Codes codes=new Codes(lengths);
   int[] table=new int[literals+distances];
   for(int i=0;i<table.length;){
     int tag=codes.read(in);
     if(tag<16) table[i++]=tag;
     else{
       require(tag!=16||i>0);
       int repeat=tag==16?3+in.take(2):tag==17?3+in.take(3):11+in.take(7);
       require(i+repeat<=table.length);
       if(tag==16) Arrays.fill(table,i,i+repeat,table[i-1]);
       i+=repeat;
     }
   }
   require(table[256]>0);
   literal=new Codes(Arrays.copyOf(table,literals));
   distance=new Codes(Arrays.copyOfRange(table,literals,table.length));
   end=in.at;
   next=(end+7)/8;
   require(next<data.length);
 }

 // The following fixed matching rules define the transport. Four recent
 // candidates per three-byte key. Long matches skip intermediate inserts.
 private static int insert(byte[] raw,int p,int[] head,int[] older){
   int key=(((raw[p]&255)<<10)^((raw[p+1]&255)<<5)^(raw[p+2]&255))&32767;
   int last=older[p&32767]=head[key];
   head[key]=p;
   return last;
 }

 byte[] restore(byte[] source,byte[] raw,int size) throws IOException{
   int[] head=new int[32768],older=new int[32768];
   byte[] original=new byte[start+SCENE-5];
   System.arraycopy(source,0,original,0,next);
   if((end&7)!=0) original[next-1]&=(1<<(end&7))-1;
   Bits out=new Bits(original,end);
   for(int p=0;p<size;){
     int length=2,back=0,limit=min(258,size-p);
     if(limit>=3){
       int q=insert(raw,p,head,older);
       for(int attempts=4;attempts>0&&q>0&&p-q<=32506;attempts--){
         int n=0;
         while(n<limit&&raw[q+n]==raw[p+n]) n++;
         if(n>length){
           length=n; back=p-q;
           if(n>=8||n==limit) break;
         }
         q=older[q&32767];
       }
     }
     if(length<3) literal.write(out,raw[p++]&255);
     else{
       int value=length-3,extra=max(0,29-Integer.numberOfLeadingZeros(value));
       if(length==258) literal.write(out,285);
       else{
         literal.write(out,257+(value>>>extra)+4*extra);
         out.put(value,extra);
       }
       value=back-1;
       extra=max(0,30-Integer.numberOfLeadingZeros(value));
       distance.write(out,(value>>>extra)+2*extra);
       out.put(value,extra);
       if(length<=4&&p+length+3<=size){
         for(int i=1;i<length;i++) insert(raw,p+i,head,older);
       }
       p+=length;
     }
   }
   literal.write(out,256);
   return Arrays.copyOf(original,(out.at+7)/8);
 }
}
}
