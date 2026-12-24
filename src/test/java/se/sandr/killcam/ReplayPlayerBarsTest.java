package se.sandr.killcam;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import net.runelite.api.IndexedObjectSet;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ReplayPlayerBarsTest {
  private static <T> T stub(Class<T> type, Function<String, Object> read) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, method, args) -> {
      Object result = read.apply(method.getName());
      return result == null && method.getReturnType() == int.class ? 0 : result;
    }));
  }

  private final List<Player> roster = new ArrayList<>();
  private final WorldView view = stub(WorldView.class, method -> {
    if (method.equals("players")) return stub(IndexedObjectSet.class, m -> roster.iterator());
    if (method.equals("npcs")) return stub(IndexedObjectSet.class, m -> List.of().iterator());
    return null;
  });
  private final PlayerComposition look = stub(PlayerComposition.class, method -> {
    if (method.equals("getEquipmentIds")) return new int[12];
    if (method.equals("getColors")) return new int[5];
    return null;
  });

  private final class Fighter {
    int hp = 30, scale = 30;
    Player target;
    final Player player;
    Fighter(String name) {
      player = stub(Player.class, method -> {
        switch (method) {
          case "getName": return name;
          case "getWorldView": return view;
          case "getWorldLocation": return new WorldPoint(3223,3218,0);
          case "getLocalLocation": return new LocalPoint(128,128,0);
          case "getPlayerComposition": return look;
          case "getHealthRatio": return hp;
          case "getHealthScale": return scale;
          case "getInteracting": return target;
          default: return null;
        }
      });
    }
  }

  private final Fighter local = new Fighter("Recorder");
  private final Fighter first = new Fighter("First");
  private final Fighter second = new Fighter("Second");

  @Test public void capturesOnlyVisibleOpponentBarsIncludingHealsAndZero() {
    var crowd = new ReplayCrowdCapture();
    roster.addAll(List.of(first.player,second.player));
    local.target = first.player;
    first.hp = -1;
    var start = crowd.sample(local.player,null,0,Integer.MAX_VALUE,null);
    assertEquals(-1,start[0].actor.playerBar);
    assertEquals(-1,start[1].actor.playerBar);
    first.hp = 14;
    var before = crowd.sample(local.player,null,21,1,first.player);
    first.hp = 8;
    var after = crowd.sample(local.player,null,30,2,first.player);
    assertEquals(14,before[0].actor.playerBar);
    assertEquals(8,after[0].actor.playerBar);
    assertEquals(-1,after[1].actor.playerBar);
    local.target = null;
    first.hp = 21;
    assertEquals(21,crowd.sample(local.player,null,150,Integer.MAX_VALUE,null)[0].actor.playerBar);
    first.hp = 0;
    assertEquals(0,crowd.sample(local.player,null,251,Integer.MAX_VALUE,null)[0].actor.playerBar);
    first.hp = -1;
    assertEquals(-1,crowd.sample(local.player,null,360,Integer.MAX_VALUE,null)[0].actor.playerBar);
    first.scale = 100;
    first.hp = 1;
    assertEquals(1,ReplayCrowdCapture.visibleBar(first.player));
    first.hp = 50;
    assertEquals(15,ReplayCrowdCapture.visibleBar(first.player));
    first.hp = 101;
    assertEquals(-1,ReplayCrowdCapture.visibleBar(first.player));
    first.scale = 0;
    assertEquals(-1,ReplayCrowdCapture.visibleBar(first.player));
  }

  private static ReplayClip fight() {
    ReplayClip clip = ReplayPkTimingTest.pk(1200,true);
    // The recorder observes an empty roster when the opponent despawns.
    clip.crowd.addVisibleFrame(10100,List.of());
    return clip;
  }

  static ReplayClip pk() {
    ReplayClip clip = fight();
    for (var frame : clip.crowd.frames)
      for (var m : frame.members) if (m.model < 0)
        m.actor.playerBar = frame.time < 2800 ? 28 : frame.time < 3400 ? 6
            : frame.time < 10000 ? 20 : frame.time == 10000 ? 0 : -1;
    return clip;
  }

  @Test public void localAndSharedPkRenderExactFillsEvenWhenSeekingBack() throws Exception {
    ReplayClip clip = pk();
    byte[] localBytes = ReplayCodec.encodePrivate(clip), shared = BattleReplayTest.send(clip,ReplayCodec.LIMIT);
    assertEquals("Mega Hard",ReplayCodec.decode(shared).pkVictim);
    assertTrue(ReplayCodec.validRelayPayload(ReplayCodec.decode(shared)));
    assertArrayEquals(localBytes,ReplayCodec.encodePrivate(ReplayCodec.decode(localBytes)));
    byte[] legacy = BattleReplayTest.send(fight(),ReplayCodec.LIMIT);
    assertFalse(ReplayPrecision.hasBars(legacy));
    assertArrayEquals(legacy, ReplayPrecision.withoutBars(shared));
    System.out.printf("PK with visible HP %d bytes, before %d, delta %d%n",shared.length,legacy.length,shared.length-legacy.length);
    for (byte[] bytes : new byte[][]{localBytes,shared,BattleReplayTest.send(clip,20480)}) {
      assertTrue(ReplayPrecision.hasBars(bytes));
      ReplayClip decoded = ReplayCodec.decode(bytes);
      var playback = new ReplayPlayback(decoded,0);
      var scene = new ReplayScene(decoded);
      var raster = new ReplayRaster();
      for (int[] check : new int[][] {{3200,6},{3700,20},{10000,0},{10200,-1},{2600,28}}) {
        int time = check[0], fill = check[1];
        scene.renderPixels(raster,1,time,playback);
        int green = 0, red = 0;
        for (int pixel : raster.rgb) {
          if (pixel == 0xff00) green++;
          if (pixel == 0xff0000) red++;
        }
        assertEquals("green at "+time,Math.max(0,fill)*5,green);
        assertEquals("red at "+time,fill<0?0:(30-fill)*5,red);
      }
    }
  }

  @Test public void barsSurviveStrippingMotionAndRemappingOnlyActualCombatants() throws Exception {
    var clip = ReplayPrecisionTest.measured(3);
    clip.combatants.remove(26);
    for (var frame : clip.crowd.frames) for (var m : frame.members)
      m.actor.playerBar = m.key == 25 ? 9 : m.key == 26 ? 13 : 27;
    byte[] full = BattleReplayTest.send(clip,ReplayCodec.LIMIT);
    var motion = ReplayCodec.decode(ReplayPrecision.withoutBars(full));
    assertNotNull(motion.crowd.frames.get(0).members[0].actor.motion);
    assertEquals(-1,motion.crowd.frames.get(0).members[0].actor.playerBar);
    var narrow = ReplayCodec.standardCopy(ReplayCodec.decode(full));
    for (byte[] bytes : new byte[][] {full,narrow}) {
      assertTrue(ReplayPrecision.hasBars(bytes));
      var shown = ReplayCodec.decode(bytes);
      var actors = shown.crowd.frames.get(0).members;
      assertEquals(2,actors.length);
      assertEquals(9,actors[0].actor.playerBar);
      assertEquals(27,actors[1].actor.playerBar);
      assertTrue(ReplayCodec.validRelayPayload(shown));
      assertFalse(ReplayPrecision.present(ReplayPrecision.strip(bytes)));
    }
  }

  @Test public void combatBarsTakePriorityWhenOnlyTheBaseAndBarsFit() throws Exception {
    var clip = ReplayPrecisionTest.measured(1);
    for (var frame : clip.crowd.frames) frame.members[0].actor.playerBar = frame.time < 5000 ? 30 : 3;
    var names = ReplayNames.fighters(clip);
    var info = new ReplayDetails(clip);
    byte[] inner = names.share(ReplayCodec.encodeForRelay(clip,true,80000-names.bytes(),true,info),80000);
    byte[] tight = info.wrap(inner,true,inner.length+info.reserve());
    assertTrue(ReplayPrecision.hasBars(tight));
    var shown = ReplayCodec.decode(tight);
    assertEquals(30,shown.crowd.frames.get(0).members[0].actor.playerBar);
    assertEquals(3,shown.crowd.frames.get(51).members[0].actor.playerBar);
    assertNull(shown.crowd.frames.get(0).members[0].actor.motion);
  }

  @Test public void aHitJustBeforeDespawnKeepsTheLastVisibleFillInItsOwnBucket() throws Exception {
    betweenSamples(true);
    betweenSamples(false);
  }

  private static void betweenSamples(boolean alreadySeen) throws Exception {
    var recorder = new ReplayRecorder();
    int start = ReplayFixture.DEATH - ReplayClip.BEFORE;
    for (int time=0; time<=ReplayClip.LENGTH; time+=100) {
      var s = ReplayFixture.sample(start+time,243);
      s.rich = true;
      s.name = "Clip Tester";
      if (time<=9500 && alreadySeen) {
        s.crowd = ReplayFixture.pkSample(start+time,243).crowd;
        s.crowd[0].actor.playerBar = 16;
      } else if (time<=9500) {
        s.crowd = new ReplayCrowd.Observation[]{new ReplayCrowd.Observation(10,-1,s.look,s.state.actor)};
      } else s.crowd = new ReplayCrowd.Observation[0];
      recorder.sample(start+time,s);
      if (time == 9500) {
        var hit = ReplayFixture.pkSample(start+9540,243);
        hit.rich = true;
        hit.name = s.name;
        hit.crowd[0].actor.playerBar = 0;
        hit.state.hitPlayer = 25;
        hit.state.hit = new int[]{0,18};
        recorder.sample(start+9540,hit);
      }
    }
    recorder.confirm(ReplayFixture.DEATH,ReplayFixture.DEATH);
    var clip = ReplayCodec.decode(ReplayCodec.encodePrivate(recorder.finish(start+ReplayClip.LENGTH)));
    int before = alreadySeen ? 16 : -1;
    assertEquals(before,clip.crowd.frames.get(clip.crowd.frameAt(9400)).members[0].actor.playerBar);
    int at = clip.crowd.frameAt(9540);
    var impact = clip.crowd.frames.get(at);
    var opponent = impact.members[clip.crowd.playerIndex(at,25)];
    assertEquals(before,opponent.actor.barAt(9539-impact.time));
    assertEquals(0,opponent.actor.barAt(9540-impact.time));
    assertEquals(0,clip.crowd.frames.get(clip.crowd.frameAt(9600)).members.length);
  }

  @Test public void invalidAndTruncatedBarsNeverBecomeHp() throws Exception {
    byte[] good = BattleReplayTest.send(pk(),80000);
    int end = 7 + (ByteBuffer.wrap(good).getShort(5)&65535);
    byte[] corrupt = good.clone();
    corrupt[end-1] ^= 1;
    assertThrows(IOException.class,()->ReplayCodec.decode(corrupt));
    assertThrows(IOException.class,()->ReplayCodec.decode(Arrays.copyOf(good,end-1)));
    byte[] bad = good.clone();
    ByteBuffer.wrap(bad).putShort(5,(short)0xffff);
    assertThrows(IOException.class,()->ReplayCodec.decode(bad));
    var invalid = pk();
    invalid.crowd.frames.get(0).members[0].actor.playerBar = 31;
    assertThrows(IOException.class,()->ReplayCodec.encodePrivate(invalid));
  }

  @Test public void playerBarsDoNotChangeTheDeathTypeOrUnconfirmedFlag() throws Exception {
    for (int kind : new int[]{ReplayDetails.HCW,ReplayDetails.HCIM,ReplayDetails.HCGIM}) {
      var c = ReplayPrecisionTest.measured(1);
      c.kind = kind;
      c.normalWorld = kind != ReplayDetails.HCW;
      c.crowd.frames.get(0).members[0].actor.playerBar = 2;
      byte[] shared = BattleReplayTest.send(c,80000);
      for (byte[] bytes : new byte[][]{shared,ReplayPrecision.withoutBars(shared),ReplayPrecision.strip(shared)}) {
        assertEquals(kind,ReplayDetails.kind(bytes));
        assertEquals(kind,ReplayCodec.decode(bytes).kind);
      }
      c.unconfirmed = c.normalWorld;
      var decoded = ReplayCodec.decode(ReplayCodec.encodePrivate(c));
      assertEquals(kind,decoded.kind);
      assertEquals(c.normalWorld,decoded.unconfirmed);
      assertEquals(2,decoded.crowd.frames.get(0).members[0].actor.playerBar);
      assertEquals(-1,decoded.crowd.frames.get(1).members[0].actor.playerBar);
    }
  }

  @Test public void battleKeepsBarsForFiftyPlayersWithoutAddingAnyToNpcs() throws Exception {
    var c = BattleFixture.record(700);
    int before = BattleReplayTest.send(c,80000).length;
    for (var frame : c.crowd.frames) for (var m : frame.members)
      if (m.model < 0) m.actor.playerBar = (frame.time/600 + m.key) % 31;
    byte[] data = BattleReplayTest.send(c,80000);
    assertTrue(data.length<=80000);
    var battle = ReplayCodec.decode(data);
    BattleReplayTest.verify(battle,50,700);
    for (var frame : battle.crowd.frames) for (var m : frame.members) {
      if (m.model < 0) assertTrue(m.actor.playerBar>=0 && m.actor.playerBar<=30);
      else assertEquals(-1,m.actor.playerBar);
    }
    System.out.printf("50v50 with HP %d bytes, before %d, delta %d%n",data.length,before,data.length-before);
  }
}
