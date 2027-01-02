package se.sandr.killcam;

import java.io.*;
import static se.sandr.killcam.Codec.check;

final class ReplaySequence{
static final int EDIT=0x48434b32,HISTORY=0x48434c31,LIMIT=192<<20,MAX_TIME=3600000+ReplayClip.AFTER;

private int count,size,time;

static void copy(InputStream in,OutputStream out) throws IOException{
 var buffer=new byte[32768];
 int total=0;
 for(int n;(n=in.read(buffer))!=-1;){
   check((total+=n)<=LIMIT,"Recording too large");
   out.write(buffer,0,n);
 }
}

int accept(int from,int to,int length) throws IOException{
 check(from>=0&&from<to&&to<=ReplayClip.LENGTH&&length>0&&length<=RealViewPacket.MAX_PACKET
    &&++count<=1024&&(size+=8+length)<=LIMIT-8&&(time+=to-from)<=MAX_TIME,"Invalid replay interval");
 return time;
}

static RealViewPacket verify(InputStream input) throws IOException{
 var in=new DataInputStream(input);
 check(in.readInt()==EDIT,"Unknown edit");
 RealViewPacket first=null;
 var limits=new ReplaySequence();
 for(int span;(span=in.readInt())!=0;){
   int n=in.readInt();
   limits.accept(span>>>16,span&65535,n);
   byte[] bytes=new byte[n];
   in.readFully(bytes);
   var part=RealViewPacket.block(bytes,true);
   if(first==null) first=part;
   var clip=part.codeClip();
   check(!clip.unconfirmed&&first.codeClip().name.equals(clip.name),"Wrong recording");
 }
 check(first!=null&&limits.time>=1000&&in.read()==-1,"Invalid edit");
 return first;
}
}
