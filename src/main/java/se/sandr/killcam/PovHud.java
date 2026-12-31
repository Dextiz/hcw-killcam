package se.sandr.killcam;

import static java.lang.Math.*;
import static java.awt.Color.*;
import static se.sandr.killcam.PovLayout.*;
import static se.sandr.killcam.PovTrack.*;
import java.awt.*;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.util.List;
import net.runelite.api.gameval.InterfaceID;
import static net.runelite.api.gameval.InterfaceID.*;

final class PovHud extends ReplayProfileCard{
 private static final Color EDGE=new Color(0x89765a),
     GLASS=new Color(35,29,22,185),GOLD=new Color(0xffbe55);
 private static final int[] TABS=PovLabels.ids("tab-sprites",14),
     ORBS=PovLabels.ids("orb-sprites",8),ACTIVE=PovLabels.ids("active-sprites",8);
 private static final int[] GROUP={COMBAT_INTERFACE,InterfaceID.STATS,-1,
     InterfaceID.INVENTORY,WORNITEMS,PRAYERBOOK,MAGIC_SPELLBOOK};
 private static final String[] STYLES=PovLabels.load("combat-styles",59);
 private static final String[] CHANNEL=PovLabels.load("channels",7);
 private static final Color[] DOT={RED,YELLOW,WHITE,GREEN,
     CYAN,MAGENTA,ORANGE};
 private static final Polygon ARROW=new Polygon(
     new int[]{0,0,4,7,10,7,12},new int[]{0,16,12,19,18,11,11},7);

 private static final int[][] FRAME=PovLabels.positions("fixed-frame",11);
 private static final int[] BOOKS={903,1580,1581,1708};
 private static final Font TITLE=BOLD.deriveFont(36f);
 private static final int DOWN=316|1<<16,WALK=PovOptions.verb("Walk here");
 final PovOptions options;
 private int width,height;

 PovHud(ReplayClip clip){
   super(clip);
   int limit=art.size()+384;
   var tape=clip.pov;
   options=new PovOptions(this);
   boolean fixed=false,resize=false,chat=false;
   for(var row : tape.rows(CAM)){
     if(PovProjection.fixed(row.v)){
       fixed=true;
       if(row.v[9]!=PovProjection.EXPANDED_HEIGHT) chat=true;
     } else if(PovProjection.resizable(row.v)) resize=true;
   }
   if(fixed){
     reserve(4,1182);
     for(int[] piece : FRAME) reserve(piece[0]);
   }
   if(resize) reserve(1177,1173,1174,1175,1176,1180,1181,542);
   if(resize || chat) reserve(1017,316,DOWN);
   reserve(1018,3051,3053,3057,169,1071,1059,1196,1438,1439,2420,1026,1027,1030);
   if(tape.total(MINIMAP)==0 || tape.rows(MINIMAP).stream().anyMatch(r -> r.v.length==2 && r.v[1]>0)){
     for(int i=0; i<DOT.length; i++) reserve(300|i<<16);
     if(tape.total(DEST)>0) reserve(422);
   }
   if(tape.total(CLICKS)>0)
     for(int i=0; i<8; i++) reserve(299|i<<16);
   reserve(TABS);
   reserve(ORBS);
   reserve(ACTIVE);
   for(Row row : tape.rows(VITAL)) reserve(book(row.v));
   if(tape.rows(PANEL).stream().anyMatch(r -> r.v.length>0 && r.v[0]==COMBAT_INTERFACE))
     for(int id=1141; id<=1158; id++) reserve(id);
   for(Row row : tape.rows(PANEL)){
     if(row.v.length==0) continue;
     if(row.v[0]==PRAYERBOOK) reserve(net.runelite.api.gameval.SpriteID.Prayerglow.ACTIVATED);
     if(extraPanel(row.v)) reserve(1048,1049,174,176,177,178,7530);
   }
   for(int ch : new int[]{STATUS,LAYOUT,ICONS})
     for(Row row : tape.rows(ch))
       for(int i=ch==LAYOUT ? ART : 0; i<row.v.length && art.size()<limit; i+=ch==ICONS ? 6 : 1)
         if(row.v[i]>0) art.put(row.v[i],null);
   for(Row row : tape.rows(TOOLTIP))
     for(int i=8; i<row.v.length && stacks.size()<288; i+=3)
       if(row.v[i]>0) stacks.put(key(row.v[i],1),null);
   PovNumbers.reserve(this);
 }

 private static int book(int[] v){
   return v.length==16 && v[10]>=0 && v[10]<BOOKS.length ? BOOKS[v[10]] : BOOKS[0];
 }

 private static double scale(int[] camera,int w,int h){
   return min((double) w/camera[10],(double) h/camera[11]);
 }

 static void viewport(Rectangle world,Sample frame){
   var c=frame.at(CAM);
   if(c.length!=12) return;
   int w=world.width,h=world.height;
   double s=scale(c,w,h);
   world.setBounds(world.x+(int) round((w-c[10]*s)/2+s*c[6]),
       world.y+(int) round((h-c[11]*s)/2+s*c[7]),
       (int) round(c[8]*s),(int) round(c[9]*s));
 }

 List<String>inspect(int x,int y,int time){
   if(width<=0 || height<=0) return List.of();
   Sample frame=clip.pov.sample(time);
   int[] c=frame.at(CAM),p=frame.at(PANEL),tip=frame.at(TOOLTIP);
   if(c.length!=12) return List.of();
   double s=scale(c,width,height);
   int u=(int) floor((x-width*.5)/s+c[10]*.5);
   int v=(int) floor((y-height*.5)/s+c[11]*.5);
   if(tip.length>=8 && inside(u,v,tip,3) || options.contains(frame,u,v)) return List.of();
   if(p.length==6 && inside(u,v,p,1))
     return inspect(frame.at(p[0]==WORNITEMS ? GEAR : BAG),PovOptions.slot(p,u,v));
   return !inside(u,v,c,6) || at(frame,c).covers(u,v) ? List.of() : null;
 }

 void paint(Graphics2D parent,Rectangle pane,Sample frame,BufferedImage terrain){
   width=pane.width;
   height=pane.height;
   var c=frame.at(CAM);
   if(c.length!=12) return;
   frame.syncHealth(clip);
   double s=scale(c,width,height);
   var g=layer(parent,pane);
   try{
     g.translate((width-c[10]*s)/2,(height-c[11]*s)/2);
     scaleUi(g,s);
     g.clipRect(0,0,c[10],c[11]);
     noTextAA(g);
     g.setFont(SMALL);
     PovLayout layout=at(frame,c);
     frame(g,layout,c);
     chat(g,layout);
     map(g,layout,frame,terrain);
     orbs(g,layout,frame);
     panel(g,layout,frame);
     PovNumbers.paint(frame.at(BUFFS),g,this,true);
     PovNumbers.paint(frame.at(DROPS),g,this,false);
     PovBooks.tooltip(g,frame,stacks,clip.publicTrack || clip.fromRelay,options.spells);
     g.setFont(BOLD);
     var cursor=frame.at(POINTER);
     options.paint(g,frame,cursor);
     pointer(g,frame,cursor,c,layout);
   } finally{
     g.dispose();
   }
 }

 private static void box(Graphics2D g,Rectangle b,Color fill){
   fill(g,fill,b.x,b.y,b.width,b.height);
   outline(g,EDGE,b.x,b.y,b.width-1,b.height-1);
 }

 private boolean stretch(Graphics2D g,int id,Rectangle b){
   var image=art.get(id);
   if(image==null) return false;
   g.drawImage(image,b.x,b.y,b.width,b.height,null);
   return true;
 }

 private void frame(Graphics2D g,PovLayout layout,int[] c){
   if(layout.fixed()){
     fill(g,BACKDROP,516,0,249,503);
     fill(g,BLACK,516,4,249,163);
     g.drawImage(art.get(4),0,4,4,c[9],null);
     for(int[] piece : FRAME)
       stamp(g,piece[0],piece[1],piece[2]);
   } else {
     if(layout.shows(BACKGROUND))
       background(g,layout.bounds(BACKGROUND),layout.transparent(CLEAR_SIDE),!layout.classic());
     for(int bar=UPPER; bar<=LOWER; bar++) if(layout.shows(bar)){
       Rectangle b=layout.bounds(bar);
       if(!layout.classic()) tile(g,b,art.get(1180),false);
       else {
         stretch(g,bar==UPPER ? 1173 : 1174,b);
         if(bar==UPPER){
           stamp(g,1175,b.x+2,b.y+b.height);
           stamp(g,1176,b.x+b.width-29,b.y+b.height);
         }
       }
     }
   }
 }

 private void chat(Graphics2D g,PovLayout layout){
   if(layout.shows(CHAT)){
     Rectangle b=layout.bounds(CHAT);
     boolean clear=layout.transparent(CLEAR_CHAT);
     if(clear || !stretch(g,1017,b)) box(g,b,clear ? GLASS : new Color(0xc3b397));
     if(b.width>=48 && b.height>=42){
       var paper=layer(g,b);
       try{
         int x=b.width-23,y=b.height-22;
         fill(paper,new Color(0x302a22),x,7,16,y-8);
         fill(paper,BORDER,x+1,23,14,y-40);
         stamp(paper,316,x,7);
         stamp(paper,DOWN,x,y-17);
         line(paper,clear ? EDGE : new Color(0x807660),8,y,b.width-10,y);
         paper.setFont(NORMAL);
         String prompt=clip.name==null ? "" : clip.name+": ";
         int end=text(paper,prompt,10,y+14,clear ? WHITE : BLACK,clear);
         text(paper,"*",end,y+14,clear ? CYAN : BLUE,clear);
         if(x>215 && y>55){
           paper.translate((x+8)/2,(y+8)/2);
           if(x>=400 && y>=76) paper.scale(2,2);
           paper.setFont(TITLE);
           String title="HC Kill Cam";
           text(paper,title,-width(paper,title)/2,
               15,clear ? GOLD : new Color(0x72583c),clear);
         }
       } finally{ paper.dispose(); }
     }
   }
   if(layout.shows(CHANNELS)){
     Rectangle b=layout.bounds(CHANNELS);
     var bar=layer(g,b);
     try{
       bar.scale(b.width/519.,b.height/23.);
       fill(bar,BACKDROP,0,0,519,23);
       stamp(bar,1018,0,0);
       for(int i=0; i<CHANNEL.length; i++){
         int x=3+i*62;
         stamp(bar,i==0 ? 3053 : 3051,x,0);
         centerText(bar,CHANNEL[i],x+28,15,WHITE);
       }
       stamp(bar,3057,437,0);
       centerText(bar,"Report",476,15,WHITE);
     } finally{ bar.dispose(); }
   }
 }

 private void icon(Graphics2D g,PovLayout layout,int slot,int id){
   if(layout.shows(slot)) fit(g,art.get(id),layout.x(slot),layout.y(slot),
       layout.w(slot),layout.h(slot),false,true);
 }

 private void orbs(Graphics2D g,PovLayout layout,Sample frame){
   icon(g,layout,XP,1196);
   icon(g,layout,WORLD,1438);
   icon(g,layout,WORLD,1439);
   icon(g,layout,WIKI,2420);
   int[] v=frame.at(VITAL),recorded=frame.at(STATUS);
   if(v.length!=16) return;
   for(int i=0; i<4; i++){
     if(!layout.shows(HP+i)) continue;
     Rectangle b=layout.bounds(HP+i);
     int cx=b.x+b.width-17,cy=b.y+b.height/2;
     int raw=i<2 ? v[i*2] : i==2 ? v[4]/100 : v[5]/10;
     int value=bound(raw,0,999);
     int percent=min(100,value*100/(i<2 ? max(1,v[i*2+1]) : 100));
     if(!stretch(g,1071,b)){
       g.setColor(BLACK);
       g.fillRoundRect(b.x,cy-14,b.width,28,22,22);
     }
     int[] defaults=i>0 && v[i==1 ? 9 : i+4]!=0 ? ACTIVE : ORBS;
     for(int j=2*i; j<2*i+2; j++){
       int id=recorded.length==8 && recorded[j]>0 ? recorded[j] : layout.art(TABS.length+j,defaults[j]);
       var image=art.get(id);
       fit(g,image==null ? art.get(defaults[j]) : image,cx,cy,26,26,true,true);
       if((j&1)==0 && percent<100){
         Shape clip=g.getClip();
         g.clipRect(cx-13,cy-13,26,26-26*percent/100);
         center(g,art.get(1059),cx,cy);
         g.setClip(clip);
       }
     }
     centerText(g,""+value,b.x+15,cy+10,
         new Color(min(255,(100-percent)*51/10),min(255,percent*51/10),0));
   }
 }

 private void map(Graphics2D g,PovLayout layout,Sample frame,BufferedImage terrain){
   var m=frame.at(MINIMAP);
   double angle=(m.length==2 ? m[0] : frame.at(CAM)[3])*PI/8192;
   for(int slot=MAP; slot<=COMPASS; slot++) if(layout.shows(slot)){
     Rectangle b=layout.bounds(slot);
     var layer=layer(g,b);
     try{
       layer.clip(new Ellipse2D.Double(0,0,b.width,b.height));
       if(slot==MAP) fill(layer,BLACK,0,0,b.width,b.height);
       layer.translate(b.width/2,b.height/2);
       layer.rotate(angle);
       if(slot==COMPASS) center(layer,art.get(169),0,0);
       else if(terrain!=null && !clip.frames.isEmpty())
         markers(layer,frame,terrain,m.length==2 ? m[1]/256. : 4);
     } finally{ layer.dispose(); }
   }
   if(layout.fixed()) stamp(g,1182,545,4);
   else if(layout.shows(MAP_FRAME)) stretch(g,1177,layout.bounds(MAP_FRAME));
 }

 private void markers(Graphics2D g,Sample frame,BufferedImage terrain,double zoom){
   var state=clip.stateAt(frame.t);
   var self=state.actor;
   int scene=clip.sceneAt(frame.t);
   var base=clip.location(scene);
   double x=ReplayScene.x(self),y=ReplayScene.y(self);
   double left=base.x-ReplayGround.RADIUS-x,bottom=base.y-ReplayGround.RADIUS-y;
   int side=(int) round(zoom*ReplayGround.SIDE);
   g.drawImage(terrain,(int) round(left*zoom),(int) round(-bottom*zoom)-side,side,side,null);
   for(var drop : clip.loot.drops) if(drop.visible(frame.t))
     dot(g,0,left+drop.tile/ReplayGround.SIDE+.5,bottom+drop.tile%ReplayGround.SIDE+.5,zoom);
   int[] dots=frame.at(DOTS),dest=frame.at(DEST);
   var crowd=clip.crowd.frames.atOrBefore(frame.t);
   if(crowd!=null && clip.sceneAt(crowd.time)==scene)
     for(var member : crowd.members){
       int role=member.model<0 ? dotRole(dots,member.key) : 1;
       dot(g,role,ReplayScene.x(member.actor)-x,ReplayScene.y(member.actor)-y,zoom);
     }
   if(state.npc!=null)
     dot(g,1,ReplayScene.x(state.npc.actor)-x,ReplayScene.y(state.npc.actor)-y,zoom);
   if(dest.length==2){
     int u=(int) round(dest[0]*zoom/128),v=(int) round(-dest[1]*zoom/128);
     var flag=art.get(422);
     if(flag!=null) g.drawImage(flag,u-1,v-15,null);
     else fill(g,RED,u,v,4,4);
   }
   fill(g,WHITE,-1,-1,3,3);
 }

 private static int dotRole(int[] dots,int key){
   for(int i=0; i<dots.length; i+=2) if(dots[i]==key) return dots[i+1];
   return 2;
 }

 private void dot(Graphics2D g,int role,double dx,double dy,double zoom){
   int x=(int) round(dx*zoom),y=(int) round(-dy*zoom);
   var image=art.get(300|role<<16);
   if(image==null) fill(g,DOT[role],x-1,y-1,3,3);
   else center(g,image,x,y);
 }

 private static boolean extraPanel(int[] p){
   return p.length==6 && p[0]==0 && p[3]>0 && p[4]>0;
 }

 private void logoutPanel(Graphics2D g,int cx,int y){
   g.setFont(NORMAL);
   centerText(g,"How much did you enjoy playing",cx,y+28,CAPTION);
   centerText(g,"Old School RuneScape today?",cx,y+45,CAPTION);
   for(int i=-2; i<=2; i++){
     int x=cx+i*37;
     g.drawImage(art.get(170),x-16,y+60,32,36,null);
     g.drawImage(art.get(7530),x-7,y+72-i*3,15,15,null);
   }
   centerText(g,"Use the buttons below to",cx,y+129,CAPTION);
   centerText(g,"logout or switch worlds safely.",cx,y+147,CAPTION);
   g.setFont(BOLD);
   for(int i=0; i<2; i++){
     int top=y+163+i*48;
     tile(g,new Rectangle(cx-46,top,94,36),art.get(1048+i),false);
     stamp(g,i==0 ? 174 : 177,cx-72,top);
     stamp(g,i==0 ? 176 : 178,cx+36,top);
     centerText(g,i==0 ? "World Switcher" : "Click here to logout",cx,top+22,WHITE);
   }
   g.setFont(SMALL);
 }

 private void panel(Graphics2D g,PovLayout layout,Sample frame){
   int[] p=frame.at(PANEL),v=frame.at(VITAL);
   int tab=p.length==6 ? p[0] : 0;
   var icons=frame.at(ICONS);
   boolean extra=extraPanel(p),quests=extra && icons.length>=6 && icons[0]==PovQuests.TITLE;
   for(int i=0; i<TABS.length; i++){
     if(!layout.shows(TAB+i)) continue;
     if(i<GROUP.length && GROUP[i]==tab || extra && i==(quests ? 2 : 10)){
       Rectangle b=layout.bounds(TAB+i);
       int id=!layout.classic() ? 1181 : i==0 ? 1026 : i==6 ? 1027 : 1030;
       if(id==1026 || id==1027)
         g.drawImage(art.get(id),b.x-(i==0 ? 4 : 1),b.y,38,b.height,null);
       else if(!stretch(g,id,b)) box(g,b,new Color(0x8c321b));
     }
     int base=i==6 ? book(v) : i==10 && !layout.classic() ? 542 : TABS[i];
     int icon=layout.art(i,base);
     icon(g,layout,TAB+i,art.get(icon)==null ? base : icon);
   }
   if(p.length!=6 || p[3]<=0 || p[4]<=0) return;
   int x=p[1],y=p[2],w=p[3],h=p[4];
   if(!layout.shows(BACKGROUND)) tile(g,new Rectangle(x,y,w,h),art.get(897),layout.transparent(CLEAR_SIDE));
   if(quests) PovQuests.draw(g,x,y,w,h,icons);
   else if(extra) logoutPanel(g,x+w/2,y);
   else if(tab==InterfaceID.STATS){
     var levels=clip.displayLevels(frame.t);
     if(levels!=null) g.drawImage(skills(levels),x,y,w,h,null);
     else centerText(g,"Levels not recorded",x+w/2,y+h/2,GOLD);
   } else if(tab==InterfaceID.INVENTORY || tab==WORNITEMS){
     boolean worn=tab==WORNITEMS;
     slots(g,x,y,worn,frame.at(worn ? GEAR : BAG),frame);
   } else if(tab==COMBAT_INTERFACE){
     var gear=frame.at(GEAR);
     int mid=x+w/2;
     for(int i=0; i<icons.length; i+=6) if(icons[i]==297){ mid+=10; break; }
     if(gear.length==22){
       String weapon=gear[8]==0 ? "Unarmed" : options.item(gear[8]);
       if(weapon!=null) centerText(g,clipped(g,weapon,w-38),mid,y+19,GOLD);
     }
     var stats=clip.displayLevels(frame.t);
     if(stats!=null) centerText(g,"Combat Lvl: "+net.runelite.api.Experience.getCombatLevel(
         stats.base(0),stats.base(3),stats.base(6),stats.base(1),stats.base(15),stats.base(9),stats.base(12)),
         mid,y+35,GOLD);
     for(int i=0; i<icons.length; i+=6){
       int code=icons[i],left=icons[i+1],top=icons[i+2],width=icons[i+3],height=icons[i+4];
       int cx=left+width/2,cy=top+height/2;
       if(code>=1141 && code<=1158){
         if(code!=1141 && code!=1150) continue;
         for(int j=i+6; j<icons.length; j+=6) if(icons[j]==code+8 && icons[j+5]==icons[i+5]){
           int right=icons[j+1],bottom=icons[j+2];
           if(right-left<6 || right-left>184 || bottom-top<6 || bottom-top>54) break;
           for(int k=0; k<9; k++){
             int u=k%3,r=k/3;
             tile(g,new Rectangle(u==2 ? right : left+6*u,r==2 ? bottom : top+6*r,
                 u==1 ? right-left-6 : 6,r==1 ? bottom-top-6 : 6),art.get(code+k),false);
           }
           if(icons[i+5]==(CombatInterface.RETALIATE_BACK&65535)){
             int tx=(right+left)/2+20;
             centerText(g,"Auto Retaliate",tx,top+19,GOLD);
             centerText(g,code==1150 ? "(On)" : "(Off)",tx,top+32,GOLD);
           }
           break;
         }
       } else if(code==297 || code>=6796 && code<=6803)
         tile(g,new Rectangle(left,top,width,height),art.get(code),false);
       else if(code>0){
         fit(g,art.get(code),left,top,width,height,false,true);
         int style=code-233;
         if(style>=0 && style<STYLES.length){
           for(int j=0; j<icons.length; j+=6)
             if(icons[j]<=-2 && icons[j+5]==icons[i+5]+1) style=-1;
           if(style>=0) centerText(g,STYLES[style],cx,top+height+11,GOLD);
         }
       } else if(code==-1 && v.length==16){
         int energy=bound(v[5],0,1000);
         fill(g,new Color(0x2c2a23),left,top-1,width,height+2);
         fill(g,new Color(0x730606),left,top,width,height);
         fill(g,new Color(0x397d3b),left,top,(width*energy+500)/1000,height);
         centerText(g,"Special Attack ("+energy/10+"%)",cx,cy+5,v[7]!=0 ? YELLOW : WHITE);
       } else if(code<=-2 && code>=-1-PovCapture.STYLES.length)
         centerText(g,PovCapture.STYLES[-2-code],cx,cy+5,GOLD);
     }
   } else {
     PovBooks.draw(g,art,tab,icons,v);
     if(tab==MAGIC_SPELLBOOK && h>=250){
       keycap(g,x+w/2-25,y+h-17,50,16,false,false,false);
       g.setFont(SMALL);
       centerText(g,"Filters",x+w/2,y+h-5,GOLD);
     }
   }
 }

 private void pointer(Graphics2D g,Sample frame,int[] mouse,int[] c,PovLayout layout){
   Row event=frame.row(ACTION),click=frame.row(CLICKS);
   if(click!=null && frame.t-click.t<280 && click.v.length==3){
     int x=click.v[0],y=click.v[1],button=click.v[2],age=frame.t-click.t;
     boolean action=event!=null && abs(event.t-click.t)<120 && event.v.length==6
         && event.v[0]!=WALK;
     var cross=button==1 && inside(x,y,c,6) && !layout.covers(x,y)
         ? art.get(299|((action ? 4 : 0)+min(3,age/70))<<16) : null;
     if(cross!=null) center(g,cross,x,y);
     else if(frame.at(PovTrack.MENU).length==0){
       int r=5+age/25;
       g.setColor(button==3 ? CYAN : button==1 ? GOLD : WHITE);
       g.drawOval(x-r,y-r,r*2,r*2);
     }
     if(button>=4) text(g,button==4 ? "+" : "-",x+9,y-5,WHITE);
   }
   if(mouse.length==3){
     g.translate(mouse[0],mouse[1]);
     if(frame.at(PovTrack.MENU).length>0) g.scale(.75,.75);
     g.setColor(mouse[2]==0 ? WHITE : GOLD);
     g.fill(ARROW);
     g.setColor(BLACK);
     g.draw(ARROW);
   }
 }
}
