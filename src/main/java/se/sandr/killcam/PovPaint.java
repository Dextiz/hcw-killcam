package se.sandr.killcam;

import static java.awt.RenderingHints.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import net.runelite.client.ui.FontManager;
import net.runelite.api.gameval.SpriteID;
import java.util.function.Consumer;
import static java.lang.Math.*;

abstract class PovPaint{
 static final Font SMALL=FontManager.getRunescapeSmallFont().deriveFont(16f),
     NORMAL=FontManager.getRunescapeFont().deriveFont(16f),
     BOLD=FontManager.getRunescapeBoldFont().deriveFont(16f),COMPACT=BOLD.deriveFont(15f);

 static int bound(int value,int low,int high){ return max(low,min(value,high)); }

 static Graphics2D layer(Graphics2D g,Rectangle b){
   return (Graphics2D) g.create(b.x,b.y,b.width,b.height);
 }

 static boolean visible(Graphics2D g,Rectangle b){ return g.hitClip(b.x,b.y,b.width,b.height); }

 static String clipped(Graphics2D g,String text,int width){
   return javax.swing.plaf.basic.BasicGraphicsUtils.getClippedString(null,g.getFontMetrics(),text,width);
 }

 static long key(int item,int qty){ return ((long) item<<32)|(qty&0xffffffffL); }

 static BufferedImage raster(BufferedImage image,int width,int height,int type,Consumer<Graphics2D>paint){
   if(image==null || width!=image.getWidth() || height!=image.getHeight() || type!=image.getType())
     image=new BufferedImage(width,height,type);
   Graphics2D g=image.createGraphics();
   try{ paint.accept(g); }
   finally{ g.dispose(); }
   return image;
 }

 static boolean inside(int x,int y,int[] box,int start){
   return x>=box[start] && y>=box[start+1]
       && x<box[start]+box[start+2] && y<box[start+1]+box[start+3];
 }

 static void fill(Graphics2D g,Color color,int x,int y,int width,int height){
   g.setColor(color);
   g.fillRect(x,y,width,height);
 }

 static void tile(Graphics2D g,Rectangle b,BufferedImage image,boolean clear){
   Composite before=g.getComposite();
   Paint paint=g.getPaint();
   if(clear) g.setComposite(AlphaComposite.SrcOver.derive(.5f));
   g.setPaint(image==null ? BACKDROP :
       new TexturePaint(image,new Rectangle(b.x,b.y,image.getWidth(),image.getHeight())));
   g.fill(b);
   g.setPaint(paint);
   g.setComposite(before);
 }

 static void outline(Graphics2D g,Color color,int x,int y,int width,int height){
   g.setColor(color);
   g.drawRect(x,y,width,height);
 }

 static void line(Graphics2D g,Color color,int x,int y,int toX,int toY){
   g.setColor(color);
   g.drawLine(x,y,toX,toY);
 }

 static void scaleUi(Graphics2D g,double s){
   g.scale(s,s);
   if(s!=rint(s)) g.setRenderingHint(KEY_INTERPOLATION,VALUE_INTERPOLATION_BILINEAR);
 }

 static void noTextAA(Graphics2D g){
   g.setRenderingHint(KEY_TEXT_ANTIALIASING,VALUE_TEXT_ANTIALIAS_OFF);
 }

 static void center(Graphics2D g,BufferedImage image,int cx,int cy){
   fit(g,image,cx,cy,0,0,true,false);
 }

 static String amount(int value,int thousands){
   return value>=10_000_000 ? value/1_000_000+"M"
       : value>=thousands ? value/1000+"K" : Integer.toString(value);
 }

 static int text(Graphics2D g,String label,int x,int y,Color color){
   return text(g,label,x,y,color,true);
 }

 private static final BitmapFont P11=new BitmapFont(),P12=new BitmapFont(),B12=new BitmapFont();

 static void loadFonts(net.runelite.api.Client client){
   P11.load(client,SpriteID.P11_FULL);
   P12.load(client,SpriteID.P12_FULL);
   B12.load(client,SpriteID.B12_FULL);
 }

 static int width(Graphics2D g,String label){ return text(g,label,0,0,null,false); }

 static int text(Graphics2D g,String label,int x,int y,Color color,boolean shadow){
   Font f=g.getFont();
   BitmapFont font=SMALL.equals(f) ? P11 : NORMAL.equals(f) ? P12 : BOLD.equals(f) || COMPACT.equals(f) ? B12 : null;
   if(font!=null){
     int w=font.draw(g,label,x,y,color,shadow);
     if(w>0) return x+w;
   }
   if(color==null) return g.getFontMetrics().stringWidth(label);
   if(shadow){
     g.setColor(Color.BLACK);
     g.drawString(label,x+1,y+1);
   }
   g.setColor(color);
   g.drawString(label,x,y);
   return x+g.getFontMetrics().stringWidth(label);
 }

 static void centerText(Graphics2D g,String text,int x,int y,Color color){
   text(g,text,x-width(g,text)/2,y,color);
 }

 private static final class BitmapFont{
   private final int[][] dots=new int[256][];
   private byte[] widths;
   private BufferedImage line;

   synchronized void load(net.runelite.api.Client client,int id){
     if(widths!=null) return;
     try{
       var metrics=client.getIndex(se.sandr.killcam.cache.IndexType.FONTS).loadData(id,0);
       if(metrics==null || metrics.length!=257) return;
       var glyphs=client.getSprites(client.getIndexSprites(),id,0);
       for(int i=32; i<256; i++){
         if(i>=127 && i<160) continue;
         var s=glyphs[i];
         int y=s.getOffsetY(),x=s.getOffsetX(),w=s.getWidth();
         if(y<0 || x<0 || y+s.getHeight()>19 || x+w>32) return;
         int[] pixels=s.getPixels(),offsets=new int[pixels.length];
         int n=0;
         for(int j=0; j<pixels.length; j++) if(pixels[j]!=0)
           offsets[n++]=(y+j/w)*1024+x+j%w;
         dots[i]=java.util.Arrays.copyOf(offsets,n);
       }
       widths=metrics;
       line=new BufferedImage(1024,20,BufferedImage.TYPE_INT_ARGB);
     } catch(RuntimeException unavailable){}
   }

   synchronized int draw(Graphics2D g,String value,int x,int y,Color ink,boolean shadow){
     int w=0;
     if(line!=null) for(int i=0; i<value.length(); i++){
       char c=value.charAt(i);
       if(c>=dots.length || dots[c]==null){ w=0; break; }
       w+=widths[c]&255;
     }
     if(w==0 || w>990) return 0;
     if(ink==null) return w;
     int[] pixels=((java.awt.image.DataBufferInt) line.getRaster().getDataBuffer()).getData();
     for(int row=0; row<pixels.length; row+=1024) java.util.Arrays.fill(pixels,row,row+w+2,0);
     for(int i=0,pos=0; i<value.length(); i++){
       char c=value.charAt(i);
       for(int p : dots[c]){
         if(shadow) pixels[pos+p+1025]=Color.BLACK.getRGB();
         pixels[pos+p]=ink.getRGB();
       }
       pos+=widths[c]&255;
     }
     int top=y-widths[256];
     g.drawImage(line,x,top,x+w+2,top+20,0,0,w+2,20,null);
     return w;
   }
 }

 static final Color BACKDROP=new Color(0x41392e),BORDER=new Color(0x5d5447),
     CAPTION=new Color(0xff981f);

 static final Color STONE=new Color(46,40,35),LIP=new Color(157,125,77),SHADOW=new Color(20,17,15);
 static final Color GOLD=new Color(0xe4ac4d),IVORY=new Color(0xf6e6c6),LIGHT=new Color(0xffdf8d),
     BRONZE=new Color(0x5b4123),PRESSED=new Color(0x554937),BADGE=new Color(0x802f20);

 static void inset(Graphics2D g,int x,int y,int width,int height,Color fill,Color light,Color dark){
   fill(g,fill,x,y,width,height);
   outline(g,dark,x,y,width-1,height-1);
   line(g,light,x,y,x+width-1,y);
   g.drawLine(x,y,x,y+height-1);
 }

 static void keycap(Graphics2D g,int x,int y,int w,int h,boolean active,boolean hot,boolean close){
   Color edge=hot ? LIGHT : active ? GOLD : LIP;
   inset(g,x,y,w,h,Color.BLACK,edge,SHADOW);
   inset(g,x+2,y+2,w-4,h-4,close ? BADGE : hot ? PRESSED : active ? BRONZE : STONE,edge,SHADOW);
   if(active) fill(g,GOLD,x+2,y+h-3,w-4,1);
 }

 static void menuFrame(Graphics2D g,int x,int y,int w,int h,String title){
   fill(g,BORDER,x,y,w,h);
   fill(g,Color.BLACK,x+1,y+1,w-2,16);
   g.drawRect(x+1,y+18,w-3,h-20);
   text(g,title,x+3,y+14,BORDER);
 }

 static void fit(Graphics2D g,BufferedImage image,int x,int y,
     int w,int h,boolean centerAnchor,boolean downscale){
   if(image==null) return;
   int iw=image.getWidth(),ih=image.getHeight();
   if(downscale &&(iw>w || ih>h)){
     double scale=min((double) w/iw,(double) h/ih);
     iw=max(1,(int) round(iw*scale));
     ih=max(1,(int) round(ih*scale));
   }
   int px=centerAnchor ? x-iw/2 : x+(w-iw)/2;
   int py=centerAnchor ? y-ih/2 : y+(h-ih)/2;
   g.drawImage(image,px,py,iw,ih,null);
 }
}
