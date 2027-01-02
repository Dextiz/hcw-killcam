package se.sandr.killcam;

import java.util.concurrent.ThreadLocalRandom;

/** Deadlines use the same monotonic clock as ReplayRelay.poll, under the relay lock. */
final class Retry{
enum Failure{ DISCONNECTED, BUSY, INCOMPATIBLE }

private long listenAt=Long.MIN_VALUE,streamAt=Long.MIN_VALUE;
private int failures;

boolean ready(long now){ return now>=listenAt;}
boolean stream(long now){ return now>=streamAt;}

void healthy(){ failures=0;}

void completed(long now,boolean ignoredStream){
 healthy();
 listenAt=now+50;
 if(ignoredStream) deferLegacy(now);
}

private void deferLegacy(long now){
 streamAt=now+ThreadLocalRandom.current().nextLong(300_000,345_000);
}

void failed(long now,boolean stream,Failure reason,int minimumDelay){
 failures=Math.min(6,failures+1);
 var random=ThreadLocalRandom.current();
 long base=1500L<<(failures-1);
 if(reason==Failure.BUSY){
   long floor=Math.max(Math.max(5000,minimumDelay),base);
   // Even an explicit Retry-After may be identical for an entire fleet.
   listenAt=now+floor+random.nextLong(10_000);
 } else {
   listenAt=now+random.nextLong(base,Math.min(60_000,base*4));
 }
 if(!stream) return;
 if(reason==Failure.INCOMPATIBLE) deferLegacy(now);
 else if(reason==Failure.BUSY||failures>=3)
   streamAt=listenAt+random.nextLong(45_000,90_000);
}
}
