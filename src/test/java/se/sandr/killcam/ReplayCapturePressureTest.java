package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayFixture.DEATH;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.function.Function;
import net.runelite.api.ActorSpotAnim;
import net.runelite.api.IndexedObjectSet;
import net.runelite.api.IterableHashTable;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import org.junit.Test;
import se.sandr.killcam.KillCamRuntime.Sample;
import se.sandr.killcam.ReplayCrowd.Observation;
import se.sandr.killcam.ReplayPrecision.Spot;

public class ReplayCapturePressureTest {
  private static final int START = DEATH - ReplayClip.BEFORE;

  private static Sample sample(int t) {
    var s = ReplayFixture.sample(START + t, 243);
    s.time = START + t;
    s.rich = true;
    s.state.npc = null;
    s.state.hit = null;
    s.state.shot = null;
    s.crowd = new Observation[0];
    return s;
  }

  private static ReplayClip finish(ReplayRecorder r) {
    assertTrue(r.confirm(DEATH + ReplayClip.AFTER, DEATH));
    var c = r.finish(DEATH + ReplayClip.AFTER);
    assertNotNull(c);
    c.killer = "mega hard";
    return c;
  }

  private static List<ReplayClip> saved(ReplayClip c) throws Exception {
    return List.of(ReplayCodec.decode(ReplayCodec.encodePrivate(c)),
        ReplayCodec.decode(BattleReplayTest.send(c, ReplayCodec.LIMIT)));
  }

  @Test public void rejectedRespawnCannotLeaveASceneWithoutAFrame() throws Exception {
    for (int count = 1020; count <= 1023; count++) {
      var r = new ReplayRecorder();
      for (int i = 0; i < count; i++) {
        var s = sample(i * ReplayClip.BEFORE / count);
        if (i < 700) s.crowdShot = new ReplayCrowd.Shot(0,55,0,600,3224,3217,3223,3218);
        else s.state.hit = new int[]{0,1};
        assertTrue(r.append(s).stored);
      }
      var marker = sample(10000);
      marker.state.hit = new int[]{0,18};
      assertTrue(r.append(marker).marked);
      r.loading(DEATH + 50);
      for (int t = 11200; t < 11500; t += 100) {
        var next = sample(t);
        next.state.hp = 50;
        next.state.actor.x = 3090;
        next.state.actor.y = 3246;
        var result = r.append(next);
        if (t == 11200) assertEquals(count == 1020, result.stored);
      }
      for (var c : saved(finish(r))) {
        assertTrue(c.frames.size() <= ReplayClip.MAX_FRAMES);
        assertEquals(0, c.healthAt(10000).hp);
        assertEquals(count == 1020 ? 1 : 0, c.sceneChanges.size());
        assertEquals(count == 1020, c.frames.get(c.frameAt(11400)).state.visible);
      }
    }
  }

  @Test public void restoredMarkerIsAcknowledgedEvenIfTheNewSceneDoesNotFit() throws Exception {
    var r = new ReplayRecorder();
    for (int i = 0; i < ReplayClip.MAX_FRAMES-1; i++) {
      var hit = sample(i * ReplayClip.BEFORE / (ReplayClip.MAX_FRAMES-2));
      hit.death = false;
      hit.state.hit = new int[]{0,1};
      assertTrue(r.append(hit).stored);
    }
    r.loading(DEATH+1);
    var respawn = health(10500,50);
    respawn.state.actor.x = 3090;
    respawn.death = true;
    assertEquals(ReplayRecorder.Recorded.RESTORED, r.append(respawn));
    assertTrue(r.confirm(DEATH+4000,respawn.time));
    for (var c : saved(r.finish(DEATH+4000))) {
      assertEquals(0,c.healthAt(10000).hp);
      assertTrue(c.sceneChanges.isEmpty());
    }
  }

  @Test public void reservedLooksStillLeaveSpaceForTheHitRecipient() throws Exception {
    for (int local : new int[]{63,64,65,105}) {
      var r = new ReplayRecorder();
      for (int t = 0; t <= 14000; t += 100) {
        var s = sample(t);
        s.look.slots[3] = 2048 + 2000 + Math.max(0, Math.min(local-1, (t-3000)/100));
        if (t <= 2400 && t % 1200 == 0) {
          s.crowd = new Observation[50];
          for (int i = 0; i < s.crowd.length; i++) {
            int key = 100 + t/1200*50 + i;
            var gear = sample(0).look;
            gear.slots[3] = 2048 + 3000 + key;
            s.crowd[i] = new Observation(key,-1,gear,s.state.actor);
          }
        } else if (t == 3000) {
          s.crowd = ReplayFixture.pkSample(START+t,243).crowd;
          s.state.hitPlayer = 25;
          s.state.hit = new int[]{0,17};
        }
        r.append(s);
      }
      for (var c : saved(finish(r))) {
        assertTrue(c.looks.size() <= ReplayClip.MAX_LOOKS);
        for (var f : c.frames)
          assertEquals(2048+2000+Math.max(0, Math.min(local-1, (f.time-3000)/100)), c.looks.get(f.look).slots[3]);
        var hit = c.frames.get(c.frameAt(3000)).state;
        assertArrayEquals(new int[]{0,17}, hit.hit);
        assertTrue(c.crowd.playerIndex(c.crowd.frameAt(3000), hit.hitPlayer) >= 0);
      }
    }
  }

  private static <T> T stub(Class<T> type, Function<String,Object> read) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p,m,args) -> {
      Object value = read.apply(m.getName());
      return value == null && m.getReturnType() == int.class ? 0 : value;
    }));
  }

  @Test public void ownHitRefreshesOnlyTheRecipientBetweenRosterSamples() throws Exception {
    var roster = new java.util.ArrayList<Player>();
    var view = stub(WorldView.class, m -> {
      if (m.equals("players")) return stub(IndexedObjectSet.class, k -> roster.iterator());
      if (m.equals("npcs")) return stub(IndexedObjectSet.class, k -> List.of().iterator());
      return null;
    });
    int[] equipment = sample(0).look.slots;
    equipment[3] = 2048+4151;
    var gear = stub(PlayerComposition.class, m -> {
      if (m.equals("getEquipmentIds")) return equipment;
      if (m.equals("getColors")) return new int[5];
      if (m.equals("getTransformedNpcId")) return -1;
      return null;
    });
    var effect = stub(ActorSpotAnim.class, m -> m.equals("getId") ? 369 : 0);
    int[] hp = {16};
    var position = new WorldPoint(3223,3218,0);
    WorldPoint[] location = {position};
    Function<String,Object> fields = m -> {
      switch (m) {
        case "getWorldView": return view;
        case "getName": return "Mega Hard";
        case "getWorldLocation": return position;
        case "getLocalLocation": return new LocalPoint(128,128,0);
        case "getPlayerComposition": return gear;
        case "getHealthScale": return 30;
        case "getHealthRatio": return hp[0];
        case "getAnimation": return 390;
        case "getSpotAnims": return hp[0] == 0 ? stub(IterableHashTable.class, k -> List.of(effect).iterator()) : null;
        default: return null;
      }
    };
    var fighter = stub(Player.class, m -> m.equals("getWorldLocation") ? location[0] : fields.apply(m));
    var local = stub(Player.class, m -> m.equals("getInteracting") ? fighter : fields.apply(m));
    roster.add(fighter);
    roster.add(stub(Player.class, m -> m.equals("getName") ? "Spare" : fields.apply(m)));
    var capture = new ReplayCrowdCapture();
    var r = new ReplayRecorder();
    r.append(sample(0));
    var prior = sample(9500);
    prior.crowd = capture.sample(local,null,prior.time,500);
    r.append(prior);
    hp[0] = 0;
    equipment[3] = 2048+861;
    var hit = sample(9540);
    hit.crowd = capture.sample(local,null,hit.time,502,fighter);
    hit.state.hitPlayer = capture.playerTarget(fighter,hit.crowd);
    hit.state.hit = new int[]{0,16};
    r.append(hit);
    assertSame(prior.crowd[1],hit.crowd[1]);
    assertNull(prior.crowd[0].actor.spots);
    assertEquals(2048+4151,prior.crowd[0].look.slots[3]);
    location[0] = new WorldPoint(3236,3218,0);
    assertEquals(-1,capture.playerTarget(fighter,capture.sample(local,null,hit.time+20,503,fighter)));
    r.append(sample(9600));
    r.append(sample(10000));
    for (var c : saved(finish(r))) {
      var frame = c.crowd.frames.get(c.crowd.frameAt(9540));
      var member = frame.members[0];
      assertEquals(9540,frame.time);
      assertEquals(2048+861,c.looks.get(~member.model).slots[3]);
      assertEquals(369,member.actor.spots[0].id);
      assertEquals(0,member.actor.playerBar);
    }
  }

  @Test public void identicalEffectsLeaveRoomForARealChange() throws Exception {
    var r = new ReplayRecorder();
    for (int t = 0; t <= 14000; t += 100) {
      var s = sample(t);
      if (t <= 10000) {
        s.crowd = ReplayFixture.pkSample(START+t,243).crowd;
        s.crowd[0].actor.spots = new Spot[]{new Spot(369,0,0)};
      }
      r.append(s);
      if (t < 8000 && t % 1000 == 0 || t == 9500) {
        var hit = sample(t+40);
        hit.crowd = ReplayFixture.pkSample(START+t+40,243).crowd;
        hit.crowd[0].actor.spots = new Spot[]{new Spot(369,t == 9500 ? 1 : 0,0)};
        hit.state.hit = new int[]{0,1};
        hit.state.hitPlayer = 25;
        r.append(hit);
      }
    }
    for (var c : saved(finish(r))) {
      var frame = c.crowd.frames.get(c.crowd.frameAt(9540));
      assertEquals(9540,frame.time);
      assertEquals(1,frame.members[0].actor.spots[0].frame);
      assertEquals(9,c.frames.stream().filter(f -> f.state.hitPlayer >= 0).count());
    }
  }

  private static Sample health(int time, int hp) {
    var s = sample(time);
    s.state.hp = hp;
    s.levels = Replay12Test.stats(hp,80,1920);
    return s;
  }

  @Test public void lateDamageSurvivesIntermediateMotionAndAllowsRecovery() throws Exception {
    for (boolean changeScene : new boolean[]{true,false}) {
      var r = new ReplayRecorder();
      r.append(health(0,18));
      r.append(health(9900,18));
      r.append(health(10000,changeScene ? 0 : 18));
      var stale = health(10010,18);
      r.append(stale);
      var hit = health(10020,18);
      hit.state.hit = new int[]{0,18};
      r.append(hit);
      if (changeScene) r.loading(DEATH+50);
      r.append(health(10075,changeScene ? 18 : 50));
      var later = health(10085,15);
      later.state.hit = new int[]{0,3};
      r.append(later);
      r.append(health(10100,18));
      for (var c : saved(finish(r))) {
        for (int t : new int[]{10000,10010,10020,10075,10085,10100}) {
          int expected = t < 10075 ? 0 : t == 10075 && !changeScene ? 50 : t == 10085 ? 15 : 18;
          assertEquals(expected,c.healthAt(t).hp);
          assertEquals(expected,c.levels.at(t).current(1));
        }
        assertEquals(18,c.frames.get(c.frameAt(10020)).state.hit[1]);
      }
      assertEquals(18,stale.state.hp);
      assertEquals(18,hit.levels.current(1));
    }
  }

  @Test public void earlyRecoveryIsNotSuppressedInManualAndPkClipsOrAtFullHp() throws Exception {
    var manual = new ReplayRecorder();
    var test = health(10000,0);
    test.death = false;
    test.test = test.devCapture = true;
    assertTrue(manual.append(test).marked);

    var main = new ReplayRecorder();
    var fighter = health(9900,18);
    fighter.crowd = ReplayFixture.pkSample(DEATH-100,243).crowd;
    main.append(fighter);
    var marker = health(10000,0);
    marker.death = false;
    var pk = main.forkForPk(marker,"Mega Hard");
    assertNotNull(pk);
    for (var r : List.of(manual,pk)) {
      var hit = health(10020,18);
      hit.state.hit = new int[]{0,1};
      r.append(hit);
      var c = ReplayCodec.decode(ReplayCodec.encodePrivate(r.finish(DEATH+4000)));
      assertEquals(18,c.healthAt(10020).hp);
      assertEquals(18,c.levels.at(10020).current(1));
    }
    var r = new ReplayRecorder();
    r.append(health(9900,50));
    r.append(health(10000,0));
    r.append(health(10075,50));
    for (var c : saved(finish(r))) assertEquals(50,c.healthAt(10075).hp);
  }
}
