package se.sandr.killcam;

import static java.lang.Math.*;
import static se.sandr.killcam.Timeline.*;
import static se.sandr.killcam.Rasterizer.*;

final class Projection{
static final int FIXED_WIDTH=765,FIXED_HEIGHT=503,TALL=476,MAX_PIXELS=1280*1024;

static boolean resizable(int[] cam){
 return cam.length==12&&!fixed(cam)
    &&Schema.between(cam[10],320,16384)&&Schema.between(cam[11],240,16384)
    &&cam[6]>=0&&cam[7]>=0&&cam[8]>0&&cam[9]>0
    &&cam[6]+cam[8]<=cam[10]&&cam[7]+cam[9]<=cam[11];
}

static int capacity(Timeline track){
 int capacity=WIDTH*HEIGHT;
 if(track!=null)
   for(Row row: track.rows(CAM)){
     int[] c=row.v;
     if(resizable(c)) capacity=max(capacity,min(MAX_PIXELS,c[10]*c[11]));
     else if(expanded(c)) capacity=max(capacity,Resolution.EXPANDED_DETAIL);
   }
 return capacity;
}

static boolean fixed(int[] cam){
 return cam.length==12&&fixed(cam[6],cam[7],cam[8],cam[9],cam[10],cam[11]);
}

static boolean fixed(int x,int y,int w,int h,int cw,int ch){
 return cw==FIXED_WIDTH&&ch==FIXED_HEIGHT&&x==4&&y==4&&w==512
     &&(h==334 || h==TALL);
}

static boolean expanded(int[] cam){ return fixed(cam)&&cam[9]==TALL;}

private final int[] camera;
private int[] next;
private float fraction;

private Projection(int[] camera){ this.camera=next=camera;}

private float value(int slot){ return mix(camera[slot],next[slot],fraction);}

private float angle(int slot){
 int a=camera[slot],delta=((next[slot]-a+8192)&16383)-8192;
 return (a+delta*fraction)/8f;
}

private static Projection sample(ReplayClip clip,int time){
 if(clip.pov==null) return null;
 var rows=clip.pov.rows(CAM);
 int index=rows.at(time);
 if(index<0) return null;
 Row row=rows.get(index);
 int[] a=row.v;
 if(a.length!=12) return null;
 var fit=new Projection(a);
 if(++index<rows.size()){
   Row next=rows.get(index);
   int[] b=next.v;
   int span=next.t-row.t;
   if(Schema.between(span,1,85)&&b.length==12&&clip.sceneAt(row.t)==clip.sceneAt(next.t)
      &&a[8]==b[8]&&a[9]==b[9]
      &&abs(a[0]-b[0])<4096
      &&abs(a[1]-b[1])<4096
      &&abs(a[2]-b[2])<4096){
     fit.next=b; fit.fraction=(time-row.t)/(float)span;
   }
 }
 return fit;
}

static boolean apply(
   ReplayClip clip,Rasterizer raster,int time,float x,float y,float ground){
 var fit=sample(clip,time);
 if(fit==null) return false;
 int[] a=fit.camera;
 raster.size(a[8],a[9],a[10],resizable(a));
 raster.reset(
     x+fit.value(0)/512f,y+fit.value(1)/512f,ground+fit.value(2)*.25f,
     fit.angle(3),fit.angle(4),0f);
 raster.focal=raster.width*fit.value(5)/a[8];
 return true;
}

static Playback.Camera manual(ReplayClip clip,int time){
 var fit=sample(clip,time);
 if(fit==null) return null;
 var c=fit.camera;
 float scale=fixed(c)?1:min(WIDTH/(float)c[10],HEIGHT/(float)c[11]);
 float yaw=Playback.Camera.normalized(fit.angle(3)),pitch=fit.angle(4);
 float az=yaw*ANGLE,elev=pitch*ANGLE;
 float ahead=(float)(fit.value(0)*sin(az)-fit.value(1)*cos(az))*.25f;
 float depth=(float)(ahead*cos(elev)+(fit.value(2)*.25f-95)*sin(elev));
 return new Playback.Camera(
     yaw,pitch,clamp(depth*FOCAL/(scale*fit.value(5)),360,5400));
}
}
