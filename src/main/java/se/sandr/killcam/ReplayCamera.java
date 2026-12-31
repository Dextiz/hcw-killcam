package se.sandr.killcam;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.UUID;
import java.util.function.Consumer;
import static java.lang.Math.*;
import static se.sandr.killcam.PovPaint.*;

final class ReplayCamera{
 private static final BufferedImage ICON=
     net.runelite.client.util.ImageUtil.loadImageResource(ReplayCamera.class,"replay/inbox-camera.png");
 private final Rectangle box=new Rectangle();
 private final ReplayInbox inbox;
 private final Consumer<UUID>play;
 private final Consumer<Point>save;
 private Point location,grab,preview;
 private UUID held;
 boolean enabled,alt;

 ReplayCamera(ReplayInbox inbox,Consumer<UUID>play,Point location,Consumer<Point>save){
   this.inbox=inbox;
   this.play=play;
   this.location=location;
   this.save=save;
 }

 void restore(Point point){
   location=point;
   cancel();
   box.setSize(0,0);
 }

 void cancel(){
   held=null;
   preview=grab=null;
   alt=false;
 }

 boolean visible(){ return enabled &&(alt || grab!=null || inbox.count()>0); }
 boolean contains(Point p){ return visible() && box.contains(p); }

 void press(Point p,boolean position){
   held=inbox.first();
   if(position) grab=new Point(p.x-box.x,p.y-box.y);
 }

 void drag(Point p,Dimension canvas){
   if(grab==null) return;
   preview=clamp(new Point(p.x-grab.x,p.y-grab.y),canvas,box.width,box.height);
   box.setLocation(preview);
 }

 void release(Point p,boolean right){
   if(grab!=null){
     if(right ? contains(p) : preview!=null) save.accept(location=right ? null : preview);
   } else if(contains(p) && held!=null && held.equals(inbox.first())){
     if(right) inbox.dismiss(held);
     else play.accept(held);
   }
   held=null;
   preview=grab=null;
 }

 static Point clamp(Point p,Dimension screen,int width,int height){
   return new Point(bound(p.x,0,screen.width-width),bound(p.y,0,screen.height-height));
 }

 static void place(Rectangle box,Point at,Dimension screen,int width,int height){
   box.setSize(width,height);
   box.setLocation(clamp(at,screen,width,height));
 }

 void draw(Graphics2D g,Dimension canvas,Rectangle replay,Point mouse){
   if(!visible()) return;
   Point at=preview!=null ? preview : location;
   if(at==null) at=new Point(max(6,canvas.width-276),12);
   place(box,at,canvas,36,36);
   if(box.intersects(replay) && !alt && grab==null){
     box.setSize(0,0);
     return;
   }
   keycap(g,box.x,box.y,36,36,true,mouse!=null && box.contains(mouse),false);
   fit(g,ICON,box.x,box.y-2,36,36,false,true);
   int n=inbox.count();
   if(n>0){
     g.setFont(COMPACT);
     String count=Integer.toString(n);
     int w=width(g,count)+6;
     inset(g,box.x+36-w,box.y+21,w,15,BADGE,LIP,Color.BLACK);
     text(g,count,box.x+39-w,box.y+33,Color.WHITE);
   }
 }
}
