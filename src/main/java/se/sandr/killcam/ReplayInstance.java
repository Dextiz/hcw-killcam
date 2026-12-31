package se.sandr.killcam;

import static se.sandr.killcam.ReplayGround.RADIUS;
import java.util.BitSet;
import net.runelite.api.WorldView;

final class ReplayInstance{
 static final int WIDTH=(2*RADIUS+15)/8,COUNT=WIDTH*WIDTH,SIDE=WIDTH*8,GRID=SIDE+1;
 static final short UNKNOWN=Short.MIN_VALUE;
 private static final int OUTSIDE=-2;
 final int x,y,plane;
 final int[][] chunks;
 final short[][] heights;
 final BitSet bridges;
 final int[] legacy;
 private final int legacyStart;

 ReplayInstance(int centerX,int centerY,int plane,BitSet bridges,boolean ordinary){
   x=start(centerX);
   y=start(centerY);
   legacyStart=legacyStart(centerX,centerY,x,y);
   this.plane=plane;
   this.bridges=bridges;
   legacy=ordinary ? null : new int[25];
   chunks=ordinary ? new int[4][] : new int[4][COUNT];
   heights=new short[4][];
 }

 private static int start(int tile){ return (tile-RADIUS)&~7; }

 private static int legacyStart(int x,int y,int startX,int startY){
   return ((x-startX)/8-2)*WIDTH+(y-startY)/8-2;
 }

 boolean ordinary(){ return legacy==null; }

 void copyLegacy(){
   if(ordinary()) return;
   for(int i=0; i<legacy.length; i++)
     legacy[i]=stored(chunks[plane][legacyStart+i/5*WIDTH+i%5]);
 }

 // Distinguish an unavailable chunk while comparing live windows. Both
 // unavailable and empty chunks have always been stored as -1 on disk.
 static int stored(int chunk){ return chunk==OUTSIDE ? -1 : chunk; }

 private static<T>T at(T[] rows,int index){
   return rows==null || index<0 || index>=rows.length ? null : rows[index];
 }

 static int index(int i,int j,int width){
   return ReplayCodec.inside(i,j,width) ? i*width+j : -1;
 }

 int chunkAt(int worldX,int worldY){ return index((worldX-x)>>3,(worldY-y)>>3,WIDTH); }

 static ReplayInstance capture(WorldView view,int plane,int x,int y,ReplayInstance last){
   if(view==null || plane<0 || plane>3) return null;
   boolean ordinary=!view.isInstance();
   var source=ordinary ? null : view.getInstanceTemplateChunks();
   var levels=view.getTileHeights();
   var flags=plane==3 ? null : view.getTileSettings();
   if(ordinary && levels==null && flags==null) return null;
   int sx=start(x),sy=start(y);
   int bx=sx-view.getBaseX(),by=sy-view.getBaseY();
   if(last!=null &&(last.plane!=plane || last.x!=sx || last.y!=sy
       || last.ordinary()!=ordinary || !ordinary && last.legacyStart!=legacyStart(x,y,sx,sy))) last=null;
   var prior=last==null ? null : last.bridges;
   var bridges=bridges(flags,source,plane,bx,by,prior,ordinary);

   // Each plane is immutable after publication. Only changed heights
   // need copying, and a completely unchanged window reuses its identity.
   ReplayInstance result=last;
   boolean changed=last==null || bridges!=prior || !last.layout(source,bx,by,false);
   for(int z=0; z<4; z++){
     var before=last==null ? null : last.heights[z];
     var layer=snapshot(at(levels,z),bx,by,before);
     if(result==last &&(changed || layer!=before)){
       result=new ReplayInstance(x,y,plane,bridges,ordinary);
       if(last!=null) System.arraycopy(last.heights,0,result.heights,0,z);
       result.layout(source,bx,by,true);
       result.copyLegacy();
     }
     if(result!=last) result.heights[z]=layer;
   }
   return result;
 }

 private boolean layout(int[][][] source,int bx,int by,boolean write){
   if(ordinary()) return true;
   for(int z=0; z<chunks.length; z++) for(int i=0; i<COUNT; i++){
     int value=chunk(source,z,(bx>>3)+i/WIDTH,(by>>3)+i%WIDTH);
     if(write) chunks[z][i]=value;
     else if(value!=chunks[z][i]) return false;
   }
   return true;
 }

 private static short[] snapshot(int[][] level,int bx,int by,short[] before){
   if(level==null) return null;
   short[] copy=before==null ? new short[GRID*GRID] : before;
   for(int i=0,index=0; i<GRID; i++){
     var row=at(level,bx+i);
     for(int v=by; v<by+GRID; v++,index++){
       int h=row!=null && v>=0 && v<row.length ? row[v] : UNKNOWN;
       short value=h> -32768 && h<32768 ?(short)-h : UNKNOWN;
       if(copy[index]==value) continue;
       if(copy==before) copy=before.clone();
       copy[index]=value;
     }
   }
   return copy;
 }

 private static int chunk(int[][][] source,int z,int x,int y){
   var level=at(source,z);
   if(level==null) return -1;
   if(x<0 || x>=level.length || y<0) return OUTSIDE;
   var row=level[x];
   if(row==null) return -1;
   if(y>=row.length) return OUTSIDE;
   return row[y]>>>26==0 ? row[y] : -1;
 }

 static boolean sameWindow(int x,int y,int[] from,ReplayInstance first,
     int nextX,int nextY,int[] to,ReplayInstance second){
   if(from==null || to==null) return from==to;
   int dx=(nextX>>3)-(x>>3),dy=(nextY>>3)-(y>>3);
   if(from.length!=25 || to.length!=25 || Math.abs(dx)>2 || Math.abs(dy)>2) return false;
   if(first!=null && second!=null)
     return first.hasSurface(x,y) && second.hasSurface(nextX,nextY) && first.sameLayout(second);
   if(from[12]>>>26!=0 || to[12]>>>26!=0) return false;
   for(int i=0; i<25; i++){
     int j=index(i/5-dx,i%5-dy,5);
     if(j>=0 &&(from[i]!=to[j] || from[i]!=-1 && from[i]>>>26!=0)) return false;
   }
   return true;
 }

 private boolean hasSurface(int worldX,int worldY){
   if(ordinary()) return true;
   int i=chunkAt(worldX,worldY);
   return i>=0 &&(chunks[plane][i]>=0 || bridge(worldX,worldY)
       && chunks.length>plane+1 && chunks[plane+1][i]>=0);
 }

 boolean sameLayout(ReplayInstance other){
   if(this==other) return true;
   if(plane!=other.plane || ordinary()!=other.ordinary()) return false;
   if(ordinary()) return true;
   for(int i=0; i<COUNT; i++){
     int wx=x+i/WIDTH*8,wy=y+i%WIDTH*8,j=other.chunkAt(wx,wy);
     if(j<0) continue;
     for(int z=0; z<=plane+1 && z<chunks.length; z++){
       if(chunks[z][i]==OUTSIDE || other.chunks[z][j]==OUTSIDE) continue;
       int tile=surface(z,i);
       if(tile!=other.surface(z,j)) return false;
       if(tile<0) continue;
       short[] a=heights[z],b=other.heights[z];
       boolean roof=z>plane;
       if(!roof &&(a==null || b==null)) continue;
       int u=(wx-x)*GRID+wy-y,v=(wx-other.x)*GRID+wy-other.y;
       for(int dx=0; dx<=8; dx++,u+=GRID,v+=GRID) for(int dy=0; dy<=8; dy++){
         int tx=wx+dx,ty=wy+dy;
         if(roof && dx<8 && dy<8 && bridge(tx,ty)!=other.bridge(tx,ty)) return false;
         if(a==null || b==null) continue;
         short h=a[u+dy],k=b[v+dy];
         if(h==UNKNOWN || k==UNKNOWN || h==k) continue;
         if(!roof || bridge(tx,ty) || bridge(tx-1,ty) || bridge(tx,ty-1) || bridge(tx-1,ty-1))
           return false;
       }
     }
   }
   return true;
 }

 private int surface(int z,int i){ return z<=plane || hasBridge(i) ? chunks[z][i] : -1; }

 private static BitSet bridges(byte[][][] settings,int[][][] source,int plane,
     int bx,int by,BitSet prior,boolean ordinary){
   var flags=at(settings,1);
   if(flags==null) return null;
   BitSet result=prior==null ? new BitSet() : prior;
   for(int i=0,bit=0; i<SIDE; i++){
     int x=bx+i;
     var row=at(flags,x);
     for(int j=0; j<SIDE; j++,bit++){
       int y=by+j;
       boolean marked=row!=null && y>=0 && y<row.length &&(row[y]&2)!=0
           &&(ordinary || chunk(source,plane+1,x>>3,y>>3)>=0);
       if(marked==result.get(bit)) continue;
       if(result==prior) result=(BitSet) prior.clone();
       result.set(bit,marked);
     }
   }
   return result;
 }

 boolean hasBridge(int index){
   if(bridges==null || bridges.isEmpty()) return false;
   int start=index/WIDTH*8*SIDE+index%WIDTH*8;
   for(int i=0; i<8; i++,start+=SIDE){
     int bit=bridges.nextSetBit(start);
     if(bit<0) return false;
     if(bit<start+8) return true;
   }
   return false;
 }

 boolean bridge(int worldX,int worldY){
   int bit=index(worldX-x,worldY-y,SIDE);
   return bridges!=null && bit>=0 && bridges.get(bit);
 }

 int height(int z,int worldX,int worldY,int fallback){
   int bit=index(worldX-x,worldY-y,GRID);
   short[] level=z>=heights.length ? null : heights[z];
   return level==null || bit<0 || level[bit]==UNKNOWN ? fallback : level[bit];
 }
}
