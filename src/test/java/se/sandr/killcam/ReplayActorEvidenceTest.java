package se.sandr.killcam;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.List;
import java.util.function.Function;
import java.lang.reflect.Proxy;
import net.runelite.api.*;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.AnimationChanged;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.api.events.NpcDespawned;
import org.junit.Test;
import se.sandr.killcam.KillCamRuntime.Sample;

public class ReplayActorEvidenceTest {
  private static final int DIGIT = 0x187ace;
  private static final int LEFT = 3220, RIGHT = 3226, MID = 3223, Y = 3218;
  private static final int END = ReplayClip.BEFORE;
  private final List<NPC> npcs = new ArrayList<>();
  private final List<Player> players = new ArrayList<>();
  private final WorldView view = stub(WorldView.class, method -> {
    switch (method) {
      case "getBaseX": case "getBaseY": return 3200;
      case "players": return stub(IndexedObjectSet.class, m -> players.iterator());
      case "npcs": return stub(IndexedObjectSet.class, m -> npcs.iterator());
      default: return null;
    }
  });
  private final PlayerComposition look = stub(PlayerComposition.class, method -> {
    switch(method) {
      case "getEquipmentIds": return new int[12];
      case "getColors": return new int[5];
      case "getTransformedNpcId": return -1;
      default: return null;
    }
  });
  private class Person<T extends Actor> {
    int hp, scale = 30;
    Actor target;
    final T actor;
    Person(Class<T> type, String name, int slot, int model, int x, int hp) {
      this.hp = hp;
      actor = stub(type, method -> {
        switch (method) {
          case "getWorldView": return view;
          case "getLocalLocation": return new LocalPoint((x-3200)*128+64,(Y-3200)*128+64,0);
          case "getWorldLocation": return new WorldPoint(x,Y,0);
          case "getName": return name;
          case "getId": return type==Player.class ? slot : model;
          case "getIndex": return slot;
          case "getAnimation": return 390;
          case "getPoseAnimation": case "getIdlePoseAnimation": return 819;
          case "getSkullIcon": return -1;
          case "getHealthRatio": return this.hp;
          case "getHealthScale": return this.scale;
          case "getInteracting": return target;
          case "getCombatLevel": return 87;
          case "getPlayerComposition": return look;
          default: return null;
        }
      });
    }
  }
  private final Person<Player> local = new Person<>(Player.class,"Observer",1,0,MID,-1);
  private final Client client = stub(Client.class, method -> {
    switch(method) {
      case "getLocalPlayer": return local.actor;
      case "getGameState": return GameState.LOGGED_IN;
      case "getWorldType": return EnumSet.of(WorldType.HARDCORE_MAIN);
      case "getWorld": return 300;
      case "getRevision": return 243;
      case "getBoostedSkillLevel": return 18;
      case "getRealSkillLevel": return 50;
      default: return null;
    }
  });

  private static <T> T stub(Class<T> type, Function<String,Object> value) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy,m,args) -> {
      Object result = value.apply(m.getName());
      if (result != null) return result;
      if (m.getReturnType()==int.class) return 0;
      if (m.getReturnType()==boolean.class) return false;
      if (m.getReturnType()==long.class) return 0L;
      return null;
    }));
  }
  private static java.lang.reflect.Field field(Object object, String name) throws Exception {
    var f = object.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return f;
  }
  private class RuntimeProbe implements AutoCloseable {
    final KillCamRuntime runtime = new KillCamRuntime();
    final ReplayEngine engine = new ReplayEngine(stub(ReplayEngine.Listener.class, m -> null));
    RuntimeProbe() throws Exception {
      field(runtime,"engine").set(runtime,engine);
      field(runtime,"client").set(runtime,client);
    }
    void motion() {
      var movement = new AnimationChanged();
      movement.setActor(local.actor);
      runtime.onAnimationChanged(movement);
    }
    void hit(Actor target) { hit(target, true); }
    void hit(Actor target, boolean mine) {
      var event = new HitsplatApplied();
      event.setActor(target);
      event.setHitsplat(stub(Hitsplat.class, m -> {
        switch (m) {
          case "getAmount": return 8;
          case "getHitsplatType": return ReplaySprites.DAMAGE_ME;
          case "isMine": return mine;
          default: return null;
        }
      }));
      runtime.onHitsplatApplied(event);
    }
    @SuppressWarnings("unchecked")
    List<Sample> samples() throws Exception {
      CaptureIsolationTest.drain(CaptureIsolationTest.captureExecutor(engine));
      var rec = field(engine,"recorder").get(engine);
      return new ArrayList<>((Deque<Sample>)field(rec,"history").get(rec));
    }
    @Override public void close(){engine.close();}
  }

  private static ReplayScene prepared(ReplayClip clip) {
    var scene = new ReplayScene(clip);
    var style = new ReplaySprites.Style();
    style.cycles = 70;
    style.fade = -1;
    style.font = 494;
    style.format = "%1";
    style.color = DIGIT;
    style.sprites = new int[]{-1,-1,-1,-1};
    scene.hitsplats.put(ReplaySprites.DAMAGE_ME,style);
    for(char ch='0';ch<='9';ch++) scene.sprites.put(0x40000000 | style.font<<8 | ch,
      new ReplayDecoration.Sprite(1,1,0,0,1,new int[]{1}));
    return scene;
  }
  private static int digitX(ReplayRaster r) {
    int x=-1;
    for (int i=0;i<r.width*r.height;i++) if (r.rgb[i]==DIGIT) {
      assertEquals("single digit",-1,x);
      x=i%r.width;
    }
    return x;
  }
  private static int amount(ReplayRaster r,int color) {
    int sum=0;
    for(int i=0;i<r.width*r.height;i++) if(r.rgb[i]==color) sum++;
    return sum;
  }
  private static int project(ReplayRaster r,ReplayClip c,int worldX){
    return (int)r.spritePoint((worldX-c.origin.x+ReplayGround.RADIUS+.5f)*128,
      (Y-c.origin.y+ReplayGround.RADIUS+.5f)*128,145)[0];
  }
  private static ReplayClip roundTrip(ReplayClip clip, boolean shared) throws Exception {
    var copy=ReplayCodec.decode(shared ? BattleReplayTest.send(clip,80000) : ReplayCodec.encodePrivate(clip));
    if(shared)assertTrue(ReplayCodec.validRelayPayload(copy));
    return copy;
  }
  private static Sample base(int t) {
    var s=ReplayFixture.sample(t+ReplayFixture.DEATH-END,243);
    s.name="Observer"; s.rich=true;
    s.state.npc=null; s.state.shot=null; s.state.hit=null;
    s.state.actor.x=MID; s.state.actor.y=Y; s.state.camera=ReplayClip.standardCamera();
    s.state.hp=t<END ? 18 : 0;
    s.crowd=new ReplayCrowd.Observation[0];
    return s;
  }
  private static ReplayClip finish(ReplayRecorder rec) {
    assertTrue(rec.confirm(END,END));
    var clip=rec.finish(ReplayClip.LENGTH);
    assertNotNull(clip);
    return clip;
  }
  private ReplayClip switchFight(boolean switchBeforeHit,boolean recycle) throws Exception {
    return switchFight(switchBeforeHit,recycle,3100);
  }
  private ReplayClip switchFight(boolean switchBeforeHit,boolean recycle,int switchAt) throws Exception {
    npcs.clear();
    var first=new Person<>(NPC.class,"First",101,260,LEFT,12);
    var second=new Person<>(NPC.class,"Second",recycle ? 101 : 102,260,RIGHT,22);
    npcs.add(first.actor);
    if(!recycle)npcs.add(second.actor);
    local.target=first.actor;
    List<Sample> samples;
    try(var run=new RuntimeProbe()){
      run.motion();
      first.hp=4;
      ((ReplayCrowdCapture)field(run.runtime,"crowd").get(run.runtime)).sampleChanged();
      if(switchBeforeHit)local.target=second.actor;
      run.hit(first.actor);
      if(recycle){
        npcs.clear();
        run.runtime.onNpcDespawned(new NpcDespawned(first.actor));
        npcs.add(second.actor);
      }
      local.target=second.actor;
      run.motion();
      if(switchAt<3100){
        ((ReplayCrowdCapture)field(run.runtime,"crowd").get(run.runtime)).sampleChanged();
        run.motion();
      }
      samples=run.samples();
    }
    assertEquals(switchAt<3100 ? 4 : 3,samples.size());
    assertEquals(101,samples.get(0).state.npc.index);
    assertEquals(8,samples.get(1).state.hit[1]);
    assertEquals(RIGHT,samples.get(2).state.npc.actor.x);
    assertNotEquals(samples.get(0).state.npc.crowdKey,samples.get(2).state.npc.crowdKey);
    var rec=new ReplayRecorder();
    for(int t=0;t<=ReplayClip.LENGTH;t+=100){
      var s = t<3000 ? samples.get(0) : t==3000 ? samples.get(1) : t<5000 ? samples.get(2) : base(t);
      if(switchAt<3100 && t>=3200 && t<5000)s=samples.get(3);
      rec.sample(t,s);
      if(t==3000 && switchAt<3100)rec.sample(switchAt,samples.get(2));
      if(t==3100 && switchAt<3100)rec.sample(switchAt+100,samples.get(3));
    }
    return finish(rec);
  }
  private void checkSwitch(boolean before,boolean recycle) throws Exception {
    var clip=switchFight(before,recycle);
    var errors=new ArrayList<String>();
    for(boolean shared:new boolean[]{false,true}){
      var c=roundTrip(clip,shared);
      var scene=prepared(c);
      var r=new ReplayRaster();
      var play=new ReplayPlayback(c,0);
      for(int t:new int[]{2900,3000,3500,4400,3000}){
        scene.renderPixels(r,1,t,play);
        var n=c.frames.get(c.frameAt(t)).state.npc;
        int expected=t<3000||t>=4400||recycle&&t>3000 ? -1 : project(r,c,LEFT);
        int actual=digitX(r);
        int green=amount(r,0x00ff00);
        int expectedGreen=(t<3000 ? 12 : t==3000 ? 4 : 22)*5;

        if((expected<0 ? actual!=-1 : Math.abs(expected-actual)>2)||expectedGreen!=green)
          errors.add(String.format("shared=%s t=%d expected x=%d green=%d got x=%d green=%d",shared,t,expected,expectedGreen,actual,green));
      }
    }
    assertTrue(errors.toString(),errors.isEmpty());
  }
  @Test public void switchAfterHit() throws Exception {checkSwitch(false,false);}
  @Test public void indexRecycledAfterHit() throws Exception {checkSwitch(false,true);}
  @Test public void localRetargetedBeforeTheOldNpcHitArrives() throws Exception {checkSwitch(true,false);}

  @Test public void changeTargetFortyMsAfterNpcHit() throws Exception {
    var clip=switchFight(false,false,3040);
    var errors=new ArrayList<String>();
    for(boolean shared:new boolean[]{false,true}){
      var c=roundTrip(clip,shared);
      var scene=prepared(c);
      var r=new ReplayRaster();
      var play=new ReplayPlayback(c,0);
      for(int t:new int[]{3000,3039,3040,3099,3100,3139,3140,3040}){
        scene.renderPixels(r,1,t,play);
        int expected=project(r,c,LEFT);
        int actual=digitX(r);

        if(Math.abs(expected-actual)>2)errors.add("shared="+shared+" t="+t+" expected="+expected+" actual="+actual);
      }
    }
    assertTrue(errors.toString(),errors.isEmpty());
  }
  private Sample roster(ReplayCrowdCapture capture,int time,Player hit) {
    var s=base(time);
    s.crowd=capture.sample(local.actor,null,time,time/20,hit);
    if(hit!=null){
      s.state.hitPlayer=capture.playerTarget(hit,s.crowd);
      assertTrue(s.state.hitPlayer>=0);
      s.state.hit=new int[]{0,8};
    }
    return s;
  }
  @Test public void indexRecycledInTheSameRosterInterval() throws Exception {
    var a=new Person<>(Player.class,"First",77,0,LEFT,13);
    var b=new Person<>(Player.class,"Second",77,0,RIGHT,6);
    players.add(a.actor);
    local.target=a.actor;
    var rec=new ReplayRecorder();
    var capture=new ReplayCrowdCapture();
    int oldKey=-1,newKey=-1;
    for(int t=0;t<=ReplayClip.LENGTH;t+=100){
      var s=roster(capture,t,null);
      rec.sample(t,s);
      if(t==3000){
        oldKey=capture.key(a.actor);
        players.clear();
        players.add(b.actor);
        local.target=b.actor;
        capture.rosterChanged();
        var replacement=roster(capture,3040,b.actor);
        assertEquals(1,replacement.crowd.length);
        assertEquals("Second",replacement.crowd[0].localLabel);
        assertEquals(6,replacement.crowd[0].actor.playerBar);
        newKey=capture.key(b.actor);
        assertNotEquals(oldKey,newKey);
        assertEquals(-1,capture.key(a.actor));
        rec.sample(3040,replacement);
      }
    }
    rec.nameKiller(END,"Observer","Second");
    var clip=finish(rec);
    var errors=new ArrayList<String>();
    for(boolean shared:new boolean[]{false,true}){
      var c=roundTrip(clip,shared);
      var scene=prepared(c);
      var r=new ReplayRaster();
      var play=new ReplayPlayback(c,0);
      for(int t:new int[]{2999,3000,3039,3040,3099,3100,3200,3040}){
        scene.renderPixels(r,1,t,play);
        var f=c.crowd.frames.get(c.crowd.frameAt(t));
        int green=amount(r,0xff00), red=amount(r,0xff0000);
        int expectedGreen=(t<3040?13:6)*5;
        int x=digitX(r);

        if(green!=expectedGreen || red!=150-expectedGreen || f.members.length!=1
           || (t<3040 ? x!=-1 : Math.abs(x-project(r,c,RIGHT))>2))
          errors.add("shared="+shared+" t="+t+" n="+f.members.length+" green="+green+" expected="+expectedGreen);
      }
    }
    assertTrue(errors.toString(),errors.isEmpty());
  }
  @Test public void playerStartsHiddenHealsDropsToZeroThenBarExpires() throws Exception {
    var a=new Person<>(Player.class,"First",77,0,LEFT,-1);
    var b=new Person<>(Player.class,"Witness",88,0,RIGHT,19);
    players.add(a.actor); players.add(b.actor);
    local.target=a.actor;
    var rec=new ReplayRecorder();
    var capture=new ReplayCrowdCapture();
    for(int t=0;t<=ReplayClip.LENGTH;t+=100){
      if(t==100){a.hp=0;capture.sampleChanged();}
      if(t==200)a.hp=-1;
      if(t==300){a.scale=100;a.hp=1;}
      if(t==400){a.scale=100;a.hp=101;}
      if(t==500){a.scale=0;a.hp=0;}
      if(t==600){a.scale=30;a.hp=20;}
      if(t==700){a.hp=-1;local.target=null;}
      var s=roster(capture,t,null);
      rec.sample(t,s);
      if(t==0){
        a.hp=7;
        rec.sample(20,roster(capture,20,a.actor));
        a.hp=15;
        capture.sampleChanged();
        rec.sample(60,roster(capture,60,null));
      }
    }
    rec.nameKiller(END,"Observer","First");
    var clip=finish(rec);
    for(boolean shared:new boolean[]{false,true}){
      var c=roundTrip(clip,shared);
      var scene=prepared(c);
      var r=new ReplayRaster();
      var play=new ReplayPlayback(c,0);
      for(int[] step:new int[][]{{0,-1},{19,-1},{20,7},{59,7},{60,15},{99,15},{100,0},
          {199,0},{200,-1},{300,1},{400,-1},{500,-1},{600,20},{700,-1},{9000,-1},{0,-1},{60,15}}){
        int t=step[0], fill=step[1];
        scene.renderPixels(r,1,t,play);
        int green=amount(r,0xff00), red=amount(r,0xff0000);
        assertEquals("green shared="+shared+" t="+t,Math.max(0,fill)*5,green);
        assertEquals("red shared="+shared+" t="+t,fill<0?0:(30-fill)*5,red);
        assertEquals(shared?1:2,c.crowd.frames.get(c.crowd.frameAt(t)).members.length);
      }

    }
  }
  @Test public void disappearingOpponentIsNotZeroHp() throws Exception {
    for(int marker:new int[]{-2,-1,0,1}){
      var first=new Person<>(Player.class,"First",77,0,LEFT,13);
      players.clear();players.add(first.actor);
      local.target=first.actor;
      var capture=new ReplayCrowdCapture();
      var rec=new ReplayRecorder();
      for(int t=0;t<END+600;t+=100){
        if(t==END){
          if(marker==-2){players.clear();capture.rosterChanged();local.target=null;}
          else first.hp=marker;
        }
        var s=roster(capture,t,null);s.death=false;s.state.hp=18;
        rec.sample(t,s);
      }
      players.clear();capture.rosterChanged();local.target=null;
      var announcement=roster(capture,END+600,null);
      announcement.death=false;announcement.state.hp=18;
      var pk=rec.forkForPk(END+600,announcement,"First");
      assertNotNull(pk);
      var clip=pk.finish(END+600+ReplayClip.AFTER);
      assertNotNull(clip);
      assertEquals(marker==0?END:END+600,clip.recordedAt);
      for(boolean shared:new boolean[]{false,true}){
        var c=roundTrip(clip,shared);
        var scene=prepared(c);
        var r=new ReplayRaster();
        var play=new ReplayPlayback(c,0);
        int t=marker==0?END:END-600;
        scene.renderPixels(r,1,t,play);
        assertEquals(18,r.header.getShort(8));
        assertEquals(marker==1?5:0,amount(r,0xff00));
        assertEquals(marker<0?0:(30-marker)*5,amount(r,0xff0000));

      }
    }
  }

  @Test public void recycledNpcCrossingTheNearbyRosterBoundary() throws Exception {
    var a=new Person<>(NPC.class,"First",101,260,MID-13,5);
    var b=new Person<>(NPC.class,"Second",101,260,RIGHT,26);
    npcs.add(a.actor);
    local.target=a.actor;
    List<Sample> samples;
    try(var run=new RuntimeProbe()){
      run.motion();
      run.hit(a.actor);
      npcs.clear();
      run.runtime.onNpcDespawned(new NpcDespawned(a.actor));
      npcs.add(b.actor);
      local.target=b.actor;
      run.motion();
      samples=run.samples();
    }
    assertEquals(3,samples.size());
    var first=samples.get(1);
    var second=samples.get(2);
    assertEquals(0,first.crowd.length);
    assertEquals(1,second.crowd.length);
    assertEquals(101,first.state.npc.index);
    assertEquals(101,second.state.npc.index);
    assertEquals(MID-13,first.state.npc.actor.x);
    assertEquals(RIGHT,second.state.npc.actor.x);
    var rec=new ReplayRecorder();
    for(int t=0;t<=ReplayClip.LENGTH;t+=100){
      var s = t<3000 ? samples.get(0) : t==3000 ? first : t<5000 ? second : base(t);
      rec.sample(t,s);
    }
    var clip=finish(rec);
    var errors=new ArrayList<String>();
    for(boolean shared:new boolean[]{false,true}){
      var c=roundTrip(clip,shared);
      var scene=prepared(c);
      var r=new ReplayRaster();
      var play=new ReplayPlayback(c,0);
      for(int t:new int[]{3100,3500,4399,4400,3100}){
        scene.renderPixels(r,1,t,play);
        int x=digitX(r);

        if(x!=-1)errors.add("shared="+shared+" t="+t+" stale digit x="+x);
      }
    }
    assertTrue(errors.toString(),errors.isEmpty());
  }
  @Test public void npcNoBarIsDistinctFromZeroWithAnIdenticalBystander() throws Exception {
    var a=new Person<>(NPC.class,"First",101,260,LEFT,-1);
    var b=new Person<>(NPC.class,"Second",102,260,RIGHT,23);
    npcs.add(a.actor);npcs.add(b.actor);
    local.target=a.actor;
    int[] ratios={-1,12,1,0,-1,22,-1};
    List<Sample> samples;
    try(var run=new RuntimeProbe()){
      for(int hp:ratios){a.hp=hp;run.motion();}
      samples=run.samples();
    }
    assertEquals(ratios.length,samples.size());
    var rec=new ReplayRecorder();
    for(int t=0;t<=ReplayClip.LENGTH;t+=100){
      rec.sample(t,t<ratios.length*100?samples.get(t/100):base(t));
    }
    var clip=finish(rec);
    for(boolean shared:new boolean[]{false,true}){
      var c=roundTrip(clip,shared);
      var scene=prepared(c);
      var r=new ReplayRaster();
      var play=new ReplayPlayback(c,0);
      for(int t:new int[]{0,99,100,200,300,399,400,500,600,300,0}){
        scene.renderPixels(r,1,t,play);
        int ratio=ratios[t/100];
        assertEquals(Math.max(0,ratio)*5,amount(r,0xff00));
        assertEquals(ratio<0?0:(30-ratio)*5,amount(r,0xff0000));
        assertEquals(101,c.frames.get(c.frameAt(t)).state.npc.index);
        assertEquals(shared?1:2,c.crowd.frames.get(c.crowd.frameAt(t)).members.length);
      }

    }
  }
  @Test public void barTimeoutAfterLastInteraction() throws Exception {
    var a=new Person<>(Player.class,"First",77,0,LEFT,17);
    players.add(a.actor);local.target=a.actor;
    var rec=new ReplayRecorder();
    var capture=new ReplayCrowdCapture();
    for(int t=0;t<=ReplayClip.LENGTH;t+=100){
      if(t==100)local.target=null;
      rec.sample(t,roster(capture,t,null));
    }
    rec.nameKiller(END,"Observer","First");
    var clip=finish(rec);
    for(boolean shared:new boolean[]{false,true}){
      var c=roundTrip(clip,shared);
      var scene=prepared(c);
      var r=new ReplayRaster();
      var play=new ReplayPlayback(c,0);
      for(int t:new int[]{0,9999,10000,10099,10100,12000,10000}){
        scene.renderPixels(r,1,t,play);
        assertEquals(t<10100?85:0,amount(r,0xff00));
        assertEquals(t<10100?65:0,amount(r,0xff0000));
        assertEquals(t<END?18:0,r.header.getShort(8));
      }

    }
  }

  @Test public void finalPlayerDespawnOnGameTickMustNotExtendHealthByATick() throws Exception {
    var first=new Person<>(Player.class,"First",77,0,LEFT,13);
    players.add(first.actor);
    local.target=first.actor;
    var rec=new ReplayRecorder();
    var capture=new ReplayCrowdCapture();
    for(int t=0;t<=3000;t+=100){
      var s=base(t);
      s.crowd=capture.sample(local.actor,null,t);
      rec.sample(t,s);
    }
    players.clear(); local.target=null;
    capture.rosterChanged();
    var end=base(3040);
    end.crowd=capture.sample(local.actor,null,3040);
    rec.sample(3040,end);
    assertEquals(-1,capture.key(first.actor));

    for(int t=3060;t<3640;t+=20)if(capture.needsSample(t)){
      var s=base(t);
      s.crowd=capture.sample(local.actor,null,t);
      rec.sample(t,s);

    }
    for(int t=3640;t<4000;t+=100){
      var s=base(t);
      s.crowd=capture.sample(local.actor,null,t);
      rec.sample(t,s);
    }
    for(int t=4000;t<=ReplayClip.LENGTH;t+=100)rec.sample(t,base(t));
    rec.nameKiller(END,"Observer","First");
    var clip=finish(rec);
    var errors=new ArrayList<String>();
    for(boolean shared:new boolean[]{false,true}){
      var c=roundTrip(clip,shared);
      var scene=prepared(c);
      var r=new ReplayRaster();
      var play=new ReplayPlayback(c,0);
      for(int t:new int[]{3039,3040,3140,3400,3639,3640,3140}){
        scene.renderPixels(r,1,t,play);
        int green=amount(r,0xff00), red=amount(r,0xff0000);

        if(t==3039 && green!=65 || t>=3140 && green+red!=0)errors.add("shared="+shared+" t="+t+" green="+green);
      }
    }
    assertTrue(errors.toString(),errors.isEmpty());
  }
  @Test public void ownHitAfterNewOpponentAlreadyObserved() throws Exception {
    var first=new Person<>(NPC.class,"First",101,260,LEFT,12);
    var second=new Person<>(NPC.class,"Second",102,260,RIGHT,22);
    npcs.add(first.actor);npcs.add(second.actor);
    local.target=first.actor;
    List<Sample> samples;
    try(var run=new RuntimeProbe()){
      run.motion();
      local.target=second.actor;
      run.motion();
      run.hit(first.actor,false);
      assertEquals("third-party bystander hit ignored",2,run.samples().size());
      first.hp=4;
      run.hit(first.actor,true);
      run.motion();
      samples=run.samples();
    }
    assertEquals(101,samples.get(0).state.npc.index);
    assertEquals(102,samples.get(1).state.npc.index);
    var rec=new ReplayRecorder();
    for(int t=0;t<=ReplayClip.LENGTH;t+=100){
      if(t==3100 && samples.size()==4)rec.sample(t,samples.get(2));
      else rec.sample(t,t<3000?samples.get(0):t<3100?samples.get(1):t<5000?samples.get(samples.size()-1):base(t));
    }
    var clip=finish(rec);
    var errors=new ArrayList<String>();
    for(boolean shared:new boolean[]{false,true}){
      var c=roundTrip(clip,shared);
      var scene=prepared(c);
      var r=new ReplayRaster();
      var play=new ReplayPlayback(c,0);
      for(int t:new int[]{3000,3100,3200,4499,4500,3200}){
        scene.renderPixels(r,1,t,play);
        int x=digitX(r),expected=t>=3100&&t<4500?project(r,c,LEFT):-1;

        if(expected<0?x!=-1:Math.abs(expected-x)>2)errors.add("shared="+shared+" t="+t+" x="+x);
      }
    }
    assertTrue(errors.toString(),errors.isEmpty());
  }
}
