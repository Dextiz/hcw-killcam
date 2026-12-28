package se.sandr.killcam;

import java.util.Arrays;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class RenderExperimentParityTest {
  @Test public void rowReusePreservesClippedSourceMappingRoundingAndOpacity() {
    Random rand = new Random(2178);
    for (boolean layer : new boolean[] {false,true}) {
      var grid = new ReplayScale.Grid();
      for (int test = 0; test < 45; test++) {
        int sw = 63 + rand.nextInt(90), sh = 40 + rand.nextInt(70);
        int dw = 128 + rand.nextInt(300), dh = sh + 1 + rand.nextInt(180);
        int vw = dw - 17, vh = dh - 11, left = -7, top = -9, opacity = rand.nextInt(256);
        int[] src = new int[sw*sh], dst = new int[vw*vh], expected = new int[vw*vh];
        for (int i=0;i<src.length;i++) src[i]=rand.nextInt();
        for (int i=0;i<dst.length;i++) expected[i]=dst[i]=rand.nextInt();
        var x = new ReplayScale.Axis(); var y = new ReplayScale.Axis();
        x.map(sw,dw,layer); y.map(sh,dh,layer);
        for (int row=-top;row<Math.min(dh,vh-top);row++) {
          for (int col=-left;col<Math.min(dw,vw-left);col++) {
            int rgb = ReplayScale.Grid.sample(src,sw,sw*y.at[row]+x.at[col],x.weight[col],y.weight[row]);
            if (opacity<255) rgb=ReplayScale.Grid.mix(0,rgb,opacity);
            int pos=(row+top)*vw+left+col;
            if (!layer) expected[pos]=rgb;
            else if(rgb!=0) expected[pos]=ReplayScale.Grid.over(expected[pos],rgb)&0xffffff;
          }
        }
        grid.blit(src,sw,sh,dst,vw,left,top,dw,dh,vw,vh,layer,opacity,0xffffff);
        assertArrayEquals(expected,dst);
      }
    }
  }

  @Test public void earlyExitsPreserveLegacyPixelCoverageDepthAndShading() throws Exception {
    Random rand = new Random(9003);
    ReplayRaster raster = new ReplayRaster();
    raster.width = raster.height = 96;
    int[] rgb = new int[96*96]; float[] depth = new float[rgb.length];
    var draw = ReplayRaster.class.getDeclaredMethod("triangle",float[].class,float[].class,float[].class,
        int[].class,ReplayMesh.Texture.class,float[][].class,int.class);
    draw.setAccessible(true);
    var depthField=ReplayRaster.class.getDeclaredField("depth");depthField.setAccessible(true);
    int[] palette = new int[256];
    for(int i=0;i<256;i++) palette[i]=(int)Math.round(255*Math.pow(i/255.0,ReplayRaster.DEFAULT_BRIGHTNESS));
    for(int scene=0;scene<12;scene++) {
      raster.reset(0,0,0,0,0,100);Arrays.fill(rgb,0x242b2a);Arrays.fill(depth,0);
      for(int face=0;face<65;face++) {
        float[][] p=new float[3][3];int[] colors=new int[3];
        for(int i=0;i<3;i++) {
          p[i][0]=rand.nextFloat()*150-25;p[i][1]=rand.nextFloat()*150-25;p[i][2]=.001f+rand.nextFloat()*.02f;
          colors[i]=face%2==0?0xABC123:rand.nextInt(0x1000000);
        }
        int alpha=face%3==0?rand.nextInt(255)+1:0;
        draw.invoke(raster,p[0],p[1],p[2],colors,null,null,alpha);
        legacy(rgb,depth,p[0],p[1],p[2],colors,alpha,palette);
      }
      assertArrayEquals(rgb,Arrays.copyOf(raster.rgb,rgb.length));
      assertArrayEquals(depth,Arrays.copyOf((float[])depthField.get(raster),depth.length),0f);
    }
  }

  private static void legacy(int[] rgb,float[] depth,float[] a,float[] b,float[] c,int[] color,int transparency,int[] palette) {
    float det=(b[1]-c[1])*(a[0]-c[0])+(c[0]-b[0])*(a[1]-c[1]);
    if(Math.abs(det)<.01f)return;
    int minX=Math.max(0,(int)Math.floor(Math.min(a[0],Math.min(b[0],c[0]))));
    int maxX=Math.min(96,(int)Math.ceil(Math.max(a[0],Math.max(b[0],c[0]))));
    int minY=Math.max(0,(int)Math.floor(Math.min(a[1],Math.min(b[1],c[1]))));
    int maxY=Math.min(96,(int)Math.ceil(Math.max(a[1],Math.max(b[1],c[1]))));
    if(minX>=maxX||minY>=maxY)return;
    float du=(b[1]-c[1])/det,dv=(c[1]-a[1])/det,duY=(c[0]-b[0])/det,dvY=(a[0]-c[0])/det;
    boolean ownsU=transparency==0||owns(b,c,det),ownsV=transparency==0||owns(c,a,det),ownsW=transparency==0||owns(a,b,det);
    float xx=minX+.5f-c[0];int ca=color[0],cb=color[1],cc=color[2];boolean flat=ca==cb&&cb==cc;
    for(int y=minY;y<maxY;y++) {
      float yy=y+.5f-c[1],u=xx*du+yy*duY,v=xx*dv+yy*dvY;
      for(int x=minX,i=y*96+x;x<maxX;x++,i++,u+=du,v+=dv) {
        float w=1-u-v;
        if(u<-.0001f||v<-.0001f||w<-.0001f)continue;
        if((!ownsU&&u<=.0001f)||(!ownsV&&v<=.0001f)||(!ownsW&&w<=.0001f))continue;
        float ua=a[2]*u,vb=b[2]*v,wc=c[2]*w,z=ua+vb+wc;
        if(z<=depth[i])continue;
        int raw=flat?ca:ReplayGround.rgb(light(ca,cb,cc,16,u,v,w),light(ca,cb,cc,8,u,v,w),light(ca,cb,cc,0,u,v,w));
        int lit=palette[raw>>16&255]<<16|palette[raw>>8&255]<<8|palette[raw&255];
        if(transparency==0){depth[i]=z;rgb[i]=lit;}
        else rgb[i]=ReplayGround.rgb(ReplayMotion.mix(lit>>16&255,rgb[i]>>16&255,transparency/256f),
            ReplayMotion.mix(lit>>8&255,rgb[i]>>8&255,transparency/256f),ReplayMotion.mix(lit&255,rgb[i]&255,transparency/256f));
      }
    }
  }
  private static boolean owns(float[] a,float[] b,float det){float dy=b[1]-a[1],dx=b[0]-a[0];return det>0?dy>0||dy==0&&dx<0:dy<0||dy==0&&dx>0;}
  private static float light(int a,int b,int c,int s,float u,float v,float w){return(a>>s&255)*u+(b>>s&255)*v+(c>>s&255)*w;}
}