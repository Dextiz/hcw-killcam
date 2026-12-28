package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.Arrays;
import org.junit.Test;

public class ReplayCombatOverlayTest {
  private static final int DIGIT = 0x187ace;

  private static ReplayClip roundTrip(ReplayClip c, boolean shared) throws Exception {
    return ReplayCodec.decode(shared ? BattleReplayTest.send(c,80000) : ReplayCodec.encodePrivate(c));
  }

  private static ReplayClip fight(boolean stack) {
    var c = ReplayPlayerBarsTest.pk();
    var bars = ReplayFixture.sample(0,243).overheads;
    bars.player_bar = true;
    c.overheads.clear();
    c.overheads.add(new ReplayClip.Overheads(0,bars));
    for (var f : c.frames) {
      f.state.actor.x = 3223;
      f.state.actor.y = 3218;
      f.state.hp = 10;
      f.state.max_hp = 50;
    }
    for (var f : c.crowd.frames) for (var m : f.members) {
      m.actor.x = stack ? 3223 : 3225;
      m.actor.y = 3218;
      m.actor.playerBar = 27;
    }
    return c;
  }

  private static ReplayScene prepared(ReplayClip c) {
    var scene = new ReplayScene(c);
    var style = new ReplaySprites.Style();
    style.cycles = 70;
    style.fade = -1;
    style.font = 494;
    style.format = "%1";
    style.color = DIGIT;
    style.sprites = new int[]{-1,-1,-1,-1};
    scene.hitsplats.put(ReplaySprites.DAMAGE_ME, style);
    for (char ch = '0'; ch <= '9'; ch++)
      scene.sprites.put(0x40000000 | style.font<<8 | ch, new ReplayDecoration.Sprite(1,1,0,0,1,new int[]{1}));
    return scene;
  }

  private static long count(ReplayRaster r, int color) {
    return Arrays.stream(r.rgb, 0, r.width * r.height).filter(p -> (p & 0xffffff) == color).count();
  }

  @Test public void twoBarsAndBothAmountsSurviveStackingInAllViewsAndAfterSeeking() throws Exception {
    for (boolean stack : new boolean[]{false,true}) for (boolean shared : new boolean[]{false,true}) {
      for (int view = 0; view < 3; view++) {
        var c = roundTrip(fight(stack), shared);
        if (view > 0) {
          var camera = view == 1 ? PovFixedTest.eye() : PovResizableTest.eye(940,720);
          camera[1] = -4000;
          camera[2] = 4000;
          c.pov = new PovTrack();
          c.pov.rows(PovTrack.CAM).add(new PovTrack.Row(0,camera));
        }
        var r = new ReplayRaster(c.pov);
        var scene = prepared(c);
        var playback = new ReplayPlayback(c,0);
        for (int t : new int[]{9600,12000,9600}) {
          scene.renderPixels(r,1,t,playback);
          if (t != 12000) {
            assertEquals(165, count(r,0xff00));
            assertEquals(135, count(r,0xff0000));
            assertEquals(3, count(r,DIGIT));
          } else assertEquals(0, count(r,DIGIT));
        }
      }
    }
  }

  private static ReplayClip switchNpc(boolean sameModel) {
    var c = ReplayFixture.clip(243);
    c.rich = c.localMotion = true;
    for (var f : c.frames) {
      f.state.hit = f.time == 3000 ? new int[]{1,8} : null;
      var npc = f.state.npc;
      npc.id = f.time < 3100 || sameModel ? 260 : 761;
      npc.index = f.time < 3100 ? 101 : 102;
      npc.crowdKey = f.time < 3100 ? 9 : 10;
      npc.actor.x = f.time < 3100 ? 3224 : 3228;
      npc.actor.y = 3218;
    }
    return c;
  }

  @Test public void oldHitsNeverFollowTheNewTargetEvenForIdenticalNpcModels() throws Exception {
    for (boolean sameModel : new boolean[]{true,false}) for (boolean shared : new boolean[]{false,true}) {
      var c = roundTrip(switchNpc(sameModel),shared);
      var r = new ReplayRaster();
      var scene = prepared(c);
      for (int t : new int[]{3000,3500,4400,3000}) {
        scene.renderPixels(r,1,t,new ReplayPlayback(c,0));
        assertEquals(t == 3000 ? 1 : 0, count(r,DIGIT));
      }
    }
  }

  @Test public void previousTargetStillInTheSceneKeepsItsOwnHit() throws Exception {
    var c = switchNpc(false);
    var old = c.frames.get(c.frameAt(3000)).state.npc;
    var member = new ReplayCrowd.Member(old.crowdKey, old.id, old.actor);
    c.crowd.frames.add(new ReplayCrowd.Frame(3100, new ReplayCrowd.Member[]{member}));
    var r = new ReplayRaster();
    var scene = prepared(c);
    scene.renderPixels(r,1,3500,new ReplayPlayback(c,0));
    assertEquals(1, count(r,DIGIT));
    var p = r.spritePoint((old.actor.x-c.origin.x+ReplayGround.RADIUS+.5f)*128,
        (old.actor.y-c.origin.y+ReplayGround.RADIUS+.5f)*128,145);
    for (int i = 0; i < r.width*r.height; i++)
      if (r.rgb[i] == DIGIT) assertEquals(p[0], i % r.width, 2);
  }

  @Test public void recycledNpcIndexCannotTakeOverAProjectileOrAdvanceTheImpact() throws Exception {
    for (int changed : new int[]{1, 2, 3, 6}) {
      var c = ReplayFixture.clip(243);
      c.rich = c.localMotion = true;
      for (var f : c.frames) {
        var s = f.state;
        s.hit = f.time == 3500 ? new int[]{1,17} : null;
        s.shot = null;
        s.npc.actor.motion = new KillCamRuntime.MotionData(64,64,-1,0,false);
        boolean second = f.time >= 3300;
        s.npc.index = second && (changed & 1) != 0 ? 71 : 70;
        s.npc.crowdKey = second && (changed & 2) != 0 ? 51 : 50;
        if ((changed & 4) != 0 && f.time <= 3000) s.npc.crowdKey = -1;
        s.npc.id = second ? 261 : 260;
        s.npc.actor.x = second ? 3231 : 3225;
        if (f.time == 3000) {
          var shot = s.shot = new KillCamRuntime.ShotData();
          shot.id = net.runelite.api.gameval.SpotanimID.ICE_BARRAGE_TRAVEL;
          shot.outgoing = true;
          shot.duration = 600;
          shot.dx = s.npc.actor.x - s.actor.x;
          shot.dy = s.npc.actor.y - s.actor.y;
        }
      }
      c = roundTrip(c, false);
      var frame = c.frames.get(c.frameAt(3000));
      var f = FlightFixture.flight(c, frame, new ReplayMotion(c,false), new ReplayMotion(c,true), null);
      assertEquals(600, f.duration);
      assertEquals(3225.5f, f.at(f.duration)[0] + c.origin.x - ReplayGround.RADIUS, 0.001f);
    }
  }

  @Test public void stackedOverheadsUseTheAvailableSideNearTheUpperEdge() {
    var labels = new ReplayDecoration.Placement(4);
    assertEquals(1, labels.place(-1,20,1,30,5,50,true));
    assertEquals(8, labels.place(-1,20,1,30,5,50,true));
    assertEquals(1, labels.place(-1,60,1,30,5,50,true));
    labels.clear();
    assertEquals(1, labels.place(-1,20,1,30,5,50,true));
  }
}
