package se.sandr.killcam;

import static java.lang.Math.*;
import static se.sandr.killcam.PovSchema.*;
import static se.sandr.killcam.PovPaint.*;
import static se.sandr.killcam.PovTrack.*;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.*;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import static java.awt.Color.*;

final class PovOptions{
 private static final String[] VERBS=PovLabels.load("verbs",PovLabels.VERB_COUNT);
 private static final java.util.regex.Pattern TINTED_VERB=
     java.util.regex.Pattern.compile("<col=[0-9a-fA-F]{1,6}>([^<>]+)(?:</col>)?");
 private static final int CAST=verb("Cast");
 private static final Color ORANGE=new Color(0xff9040);
 private static final int MAX_LABELS=192;
 private final Map<Integer,String>labels=new LinkedHashMap<>();
 private final Iterator<Map.Entry<Integer,String>>definitions;
 Map<Integer,String[]>spells;
 private static final Color[] INK={WHITE,WHITE,YELLOW,ORANGE,CYAN,GREEN,GREEN};

 static int verb(String option){
   if(option==null || option.isEmpty() || option.length()>64) return 0;
   if(option.charAt(0)=='<'){
     var colour=TINTED_VERB.matcher(option);
     if(!colour.matches()) return 0;
     option=colour.group(1);
   }
   for(int i=1; i<VERBS.length; i++) if(VERBS[i].equalsIgnoreCase(option)) return i;
   return 0;
 }

 private static int key(int kind,int id){ return (kind<<20)|id; }

 private final ReplayProfileCard card;
 private final Rectangle menu=new Rectangle();

 PovOptions(ReplayProfileCard card){
   this.card=card;
   var clip=card.clip;
   var tape=clip.pov;
   for(Row row : tape.rows(OPTIONS))
     for(int i=1; i<row.v.length; i+=3) reserve(row.v[i],row.v[i+1]);
   for(Row row : tape.rows(HOVER)) if(row.v.length==6) reserve(row.v[3],row.v[4]);
   for(Row row : tape.rows(MENU))
     for(int i=7; i<row.v.length; i+=3) reserve(ITEM,row.v[i]);
   for(Row row : tape.rows(GEAR)) if(row.v.length==22) reserve(ITEM,row.v[8]);
   if(!clip.publicTrack && !clip.fromRelay)
     labels.replaceAll((k,old) -> k>>>20==PERSON ? clip.names.get(k&0xfffff) : old);
   definitions=labels.entrySet().iterator();
 }

 private void reserve(int kind,int id){
   if(kind>=PERSON && kind<=OBJECT &&(kind!=ITEM || id>0) && labels.size()<MAX_LABELS)
     labels.put(key(kind,id),null);
 }

 String item(int id){ return labels.get(key(ITEM,id)); }

 static String plain(String name){
   return name==null || name.indexOf('<')<0 ? name : net.runelite.client.util.Text.removeTags(name);
 }

 static boolean named(String name){
   return name!=null && !name.isBlank() && !"null".equalsIgnoreCase(name) && name.length()<=80;
 }

 boolean load(Client client,int maxItem){
   if(spells==null) spells=PovBooks.descriptions(client,card.clip.pov);
   for(int i=0; i<6 && definitions.hasNext(); i++){
     var entry=definitions.next();
     int kind=entry.getKey()>>>20,id=entry.getKey()&0xfffff;
     try{
       String name=kind==MONSTER ? client.getNpcDefinition(id).getName()
           : kind==OBJECT ? client.getObjectDefinition(id).getName()
           : kind==ITEM && id<maxItem ? client.getItemDefinition(id).getName() : null;
       if(named(name)) entry.setValue(plain(name));
     } catch(RuntimeException unavailable){}
   }
   return !definitions.hasNext();
 }

 static int slot(int[] p,int x,int y){
   if(p.length!=6 || p[0]!=InterfaceID.INVENTORY && p[0]!=InterfaceID.WORNITEMS) return -1;
   return ReplayProfileCard.slot(x-p[1],y-p[2],p[0]==InterfaceID.WORNITEMS);
 }

 private Rectangle menuBounds(Sample frame,int[] m){
   int y=m[1],h=22+(m.length-5)/3*15;
   if(m[3]>=37) h=min(m[3],h);
   if(m.length==WIDTHS[MENU] && m[3]>h){
     var cam=frame.at(CAM);
     var point=card.clip.pov.at(POINTER,frame.row(MENU).t);
     if(cam.length==12 && point.length==3) y=bound(point[1],0,cam[11]-h);
   }
   menu.setBounds(m[0],y,bound(m[2],106,480),h);
   return menu;
 }

 boolean contains(Sample frame,int u,int v){
   var m=frame.at(MENU);
   return m.length>=8 && menuBounds(frame,m).contains(u,v);
 }

 private int opponent(int[] m,int time){
   int follows=0;
   for(int i=5; i<m.length; i+=3) if("Follow".equals(VERBS[m[i]])) follows++;
   if(follows!=1) return -1;
   var frame=card.clip.crowd.frames.atOrBefore(time);
   int key=-1;
   if(frame!=null)
     for(var a : frame.members) if(a.model<0){
       if(key>=0) return -1;
       key=a.key;
     }
   return key;
 }

 void paint(Graphics2D g,Sample frame,int[] cursor){
   var m=frame.at(MENU);
   if(m.length==0) paintHover(g,frame);
   if(m.length<8) return;
   var box=menuBounds(frame,m);
   int height=box.height,x=box.x,y=box.y,w=box.width;
   int rows=(m.length-5)/3;
   var detail=frame.at(OPTIONS);
   if(detail.length!=1+rows*3) detail=NONE;
   int time=frame.row(MENU).t;
   var tape=card.clip.pov;
   var point=tape.at(POINTER,time);
   var p=tape.at(PANEL,time);
   int slot=point.length==3 ? slot(p,point[0],point[1]) : -1;
   var names=card.clip.sharedNames;
   int actor=slot<0 && !names.empty() ? opponent(m,time) : -1;
   String actorName=actor<0 ? null : names.get(actor);
   int[] data=slot<0 ? NONE : tape.at(p[0]==InterfaceID.WORNITEMS ? GEAR : BAG,time);
   String item=slot>=0 && slot<data.length ? card.itemNames.get(data[slot]) : null;
   menuFrame(g,x,y,w,height,rows==16 && m[3]>height ? "Choose Option ..." : "Choose Option");
   var clip=g.getClip();
   g.clipRect(x+2,y+18,w-4,height-20);
   boolean hover=m[3]<height+15 && cursor.length==3 && cursor[0]>=x && cursor[0]<x+w;
   int combat=detail.length>0 ? detail[0] : 0;
   for(int i=0; i<rows; i++){
     int v=m[5+3*i],id=m[7+3*i],base=y+31+15*i;
     boolean over=hover && cursor[1]>base-13 && cursor[1]<=base+2;
     int n=1+i*3,right=draw(g,x+3,base,v,over,detail,n,combat,id,frame);
     if(id>0 || detail.length>0 && detail[n]!=EMPTY || "Cancel".equals(VERBS[v])) continue;
     if(item!=null) text(g," "+item,right,base,ORANGE);
     else if(actorName!=null){
       switch(VERBS[v]){
         case "Attack": case "Follow": case "Trade with": case "Walk here":
           level(g,text(g," "+actorName,right,base,WHITE),base,names.combat(actor),combat);
       }
     }
   }
   g.setClip(clip);
 }

 private void paintHover(Graphics2D g,Sample frame){
   var h=frame.at(HOVER);
   if(h.length!=6 || frame.at(DRAG).length!=0) return;
   var cam=frame.at(CAM);
   int x=4+(cam.length==12 ? cam[6] : 0),y=16+(cam.length==12 ? cam[7] : 0);
   int right=draw(g,x,y,h[0],false,h,3,h[2],0,frame);
   if(h[1]>0) text(g," / "+h[1]+" more options",right,y,WHITE);
 }

 private int draw(Graphics2D g,int x,int y,int verb,boolean highlight,int[] v,
     int start,int combat,int fallback,Sample frame){
   if(verb<=0 || verb>=VERBS.length) return x;
   x=text(g,VERBS[verb],x,y,highlight ? YELLOW : WHITE);
   int kind=fallback>0 ? ITEM : EMPTY,id=fallback,level=0;
   if(v.length>=start+3 && v[start]!=EMPTY){
     kind=v[start];
     id=v[start+1];
     level=v[start+2];
   }
   String name=labels.get(key(kind,id));
   if(kind==SPELL) name=PovLabels.name(InterfaceID.MAGIC_SPELLBOOK,id,0);
   if(kind==PRAYER){
     var icons=frame.at(ICONS);
     for(int i=0; i<icons.length && name==null; i+=6)
       if(icons[i+5]==id) name=PovLabels.name(InterfaceID.PRAYERBOOK,id,icons[i]);
   }
   if(name==null) return x;
   if(verb==CAST && kind!=SPELL){
     var vital=frame.at(VITAL);
     String spell=vital.length==16 ? PovLabels.name(InterfaceID.MAGIC_SPELLBOOK,vital[11],0) : null;
     if(spell!=null){
       x=text(g," "+spell,x,y,GREEN);
       x=text(g," ->",x,y,WHITE);
     }
   }
   Color ink=kind>=0 && kind<INK.length ? INK[kind] : WHITE;
   x=text(g," "+name,x,y,ink);
   return level(g,x,y,level,combat);
 }

 private int level(Graphics2D g,int x,int y,int level,int combat){
   if(level>0)
     x=text(g,"  (level-"+level+")",x,y,level==combat ? YELLOW : level>combat ? RED : GREEN);
   return x;
 }
}
