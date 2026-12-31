package se.sandr.killcam;

import static se.sandr.killcam.DeathLife.Ack.*;

abstract class DeathLife{
 enum Ack{ READY,MARKING,CONFIRMING,FAILED,CONFIRMED }

 String owner;
 int world;
 Ack ack=READY;
 private boolean sawZero,recovered;
 long marker=-1;

 abstract boolean evidence(long now);
 abstract void reset();

 void begin(String name,int world){
   reset();
   owner=name;
   this.world=world;
 }

 void clearMarker(){
   marker=-1;
   sawZero=recovered=false;
   ack=READY;
 }

 boolean matches(String name,int world){
   return owner!=null && this.world==world && owner.equals(name);
 }

 void health(String name,int world,int hp){
   if(marker>=0 && matches(name,world)){
     sawZero|=hp==0;
     recovered|=sawZero && hp>0;
   }
 }

 void marked(long now){ marked(now,false); }

 void marked(long now,boolean observedZero){
   if(marker>=0) return;
   marker=now;
   sawZero=observedZero;
 }

 boolean expired(long now){ return marker>=0 && now-marker>ReplayRecorder.CONFIRM_WINDOW; }

 boolean newLife(long now){
   return recovered && ack!=CONFIRMED && now-marker>ReplayClip.AFTER
       &&(ack==FAILED || expired(now) || !evidence(now));
 }

 void markerQueued(long time){ if(marker==time && ack==READY) ack=MARKING; }
 void confirmQueued(long time){ if(marker==time && ack==READY) ack=CONFIRMING; }

 void markerResult(long time,boolean ok){
   if(marker==time && ack==MARKING) ack=ok ? READY : FAILED;
 }

 void confirmResult(long time,boolean ok){
   if(marker!=time || ack!=CONFIRMING) return;
   if(ok) confirmed();
   else ack=FAILED;
 }

 void confirmed(){ ack=CONFIRMED; }

 long ready(long now){
   return marker>=0 && !expired(now) && ack==READY && evidence(now) ? marker : -1;
 }
}
