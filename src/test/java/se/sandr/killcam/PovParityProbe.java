package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import javax.imageio.ImageIO;
import net.runelite.api.gameval.InterfaceID;

public final class PovParityProbe {
  private static void row(PovTrack t,int ch,int time,int... v){t.rows(ch).add(new Row(time,v));}
  private static PovTrack tracked(int w,int h,boolean fixed,boolean classic) {
    var t = new PovTrack();
    row(t,CAM,0,fixed?PovFixedTest.eye():PovResizableTest.eye(w,h));
    int x=fixed?547:w-202,y=fixed?205:h-300;
    int[] tabs={InterfaceID.INVENTORY,InterfaceID.WORNITEMS,InterfaceID.STATS,
      InterfaceID.PRAYERBOOK,InterfaceID.MAGIC_SPELLBOOK,InterfaceID.COMBAT_INTERFACE,0};
    int[] bag=new int[56], gear=new int[22];
    for(int i=0;i<bag.length;i+=2){bag[i]=995+i;bag[i+1]=i%4==0?100001+i:1;}
    for(int i=0;i<gear.length;i+=2){gear[i]=4151+i;gear[i+1]=1;}
    row(t,BAG,0,bag);row(t,GEAR,0,gear);
    row(t,VITAL,0,58,99,77,99,9910,1000,1,1,1,1,0,-1,2,0,0,0);
    row(t,VITAL,4500,4,99,27,99,2020,300,0,0,0,0,1,6,-1,0,0,0);
    for(int i=0;i<tabs.length;i++) row(t,PANEL,i*2000,tabs[i],x,y,190,261,fixed?0:1);
    row(t,MINIMAP,0,0,1024);row(t,MINIMAP,6000,2048,1024);
    row(t,MINIMAP,12000,0,0);
    row(t,ICONS,6000,115,x+21,y+12,32,31,1,116,x+59,y+12,32,31,2);
    row(t,ICONS,8000,50,x+21,y+12,32,31,6,51,x+59,y+12,32,31,7);
    row(t,ICONS,10000,233,x+21,y+12,34,24,1,234,x+60,y+12,34,24,2);
    row(t,ICONS,12000,NONE);
    row(t,POINTER,0,x+34,y+23,0);row(t,POINTER,50,x+35,y+25,1);
    row(t,CLICKS,80,x+34,y+23,1);
    row(t,DRAG,100,0,995,3,4);row(t,DRAG,800,NONE);
    row(t,POINTER,900,300,325,0);row(t,POINTER,7000,380,328,0);
    row(t,MENU,7000,300,300,160,52,0,2,0,0,3,0,0);
    row(t,MENU,7400,NONE);
    row(t,DROPS,0,-124,300<<16|120,40<<16|16,0xffffffff,0);
    row(t,DROPS,1000,NONE);
    row(t,BUFFS,0,450,420<<16|20,31<<16|29,0xffffffff,0);
    row(t,BUFFS,7000,NONE);
    if(!fixed){
      int mode=classic?InterfaceID.TOPLEVEL_OSRS_STRETCH:InterfaceID.TOPLEVEL_PRE_EOC;
      int[] geom=PovResizableTest.geometry(mode,w,h,classic?0:3);
      var l=new PovLayout(geom);
      l.box(PovLayout.CHAT,5,h-160,450,130);l.box(PovLayout.CHANNELS,5,h-26,450,24);
      l.box(PovLayout.MAP,w-158,8,152,152);l.box(PovLayout.COMPASS,w-177,5,35,35);
      l.box(PovLayout.MAP_FRAME,w-182,0,182,166);
      l.box(PovLayout.HP,w-211,47,57,34);l.box(PovLayout.PRAYER,w-211,81,57,34);
      l.box(PovLayout.RUN,w-201,113,57,34);l.box(PovLayout.SPECIAL,w-179,138,57,34);
      l.box(PovLayout.UPPER,w-231,h-335,231,36);l.box(PovLayout.LOWER,w-231,h-36,231,36);
      l.box(PovLayout.BACKGROUND,w-218,h-298,204,261);
      for(int i=0;i<14;i++) l.box(PovLayout.TAB+i,w-231+(i%7)*33,h-(i<7?335:36),33,36);
      row(t,LAYOUT,0,geom);
    }
    return t;
  }
  @SuppressWarnings("unchecked")
  private static <K> void fill(PovHud hud,String field) throws Exception {
    var f=PovHud.class.getDeclaredField(field);f.setAccessible(true);
    var map=(Map<K,BufferedImage>)f.get(hud);
    for(K key:map.keySet()){
      int k=key.hashCode();int w=7+Math.floorMod(k,31),h=7+Math.floorMod(k/31,28);
      var icon=new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB);var g=icon.createGraphics();
      g.setColor(new Color(0xff000000|((k*131071)&0xffffff),true));g.fillRect(1,1,w-2,h-2);
      g.setColor(Color.WHITE);g.drawLine(1,1,w-2,h-2);g.dispose();map.put(key,icon);
    }
  }
  public static void main(String[] args) throws Exception {
    Path output=Path.of(args[0]);Files.createDirectories(output);
    int[] times={0,150,950,2200,4300,6100,7120,8200,10250,12100};
    for(int mode=0;mode<3;mode++) {
      int w=mode==0?765:1280,h=mode==0?503:720;
      var tape=tracked(w,h,mode==0,mode==1);byte[] base={9,3,5};
      byte[] encoded=tape.encode(base);Files.write(output.resolve("view-"+mode+".bin"),encoded);
      tape=PovTrack.playable(encoded,base);
      var levels=new ReplayLevels();levels.observe(0,Replay12Test.stats(58,99,1920));
      var hud=new PovHud(tape,levels,"Pilot",new PovCursor(0));fill(hud,"art");fill(hud,"stacks");
      var world=new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB);var g=world.createGraphics();
      g.setColor(new Color(0xff456789));g.fillRect(0,0,w,h);g.dispose();
      for(int t:times){
        var image=new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB);
        if(mode==0) hud.composeFixed(image,world,null,t);
        else {var c=image.createGraphics();c.drawImage(world,0,0,null);hud.paintResizable(c,w,h,t,null,hud.resizeAt(t));hud.mouseover(c,w,h,t,0);c.dispose();}
        ImageIO.write(image,"png",output.resolve("frame-"+mode+"-"+t+".png").toFile());
      }
    }
  }
}
