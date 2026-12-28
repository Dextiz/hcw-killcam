package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.List;
import net.runelite.api.gameval.AnimationID;
import net.runelite.api.gameval.SpotanimID;
import org.junit.Test;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.ReplayCrowd.Member;
import se.sandr.killcam.ReplayCrowd.Shot;
import se.sandr.killcam.ReplayPrecision.Spot;

public class ReplayBowsTest {
  private static final int DRAW = SpotanimID.WILD_CAVE_BOW_ARROW_LAUNCH02;
  private static final int FLY = SpotanimID.WILD_CAVE_BOW_ARROW_TRAVEL02;

  private static ActorData actor(int x, int y, int yaw) {
    var a = new ActorData();
    a.x = x;
    a.y = y;
    a.yaw = yaw;
    a.motion = new KillCamRuntime.MotionData(64, 64, -1, 0, false);
    return a;
  }

  private static ReplayClip aligned(Member... others) {
    ReplayClip clip = new ReplayClip();
    clip.origin = new ReplayClip.Location(0, 0, 100, 100, null);
    var state = new KillCamRuntime.State();
    state.actor = actor(100, 100, 0);
    clip.frames.add(new ReplayClip.Frame(0, 0, state));
    for (int i = 0; i < 4; i++) {
      var bow = actor(100, 99, 1149);
      bow.seq = AnimationID.HUMAN_BOW;
      if (i < 3) bow.spots = new Spot[] {new Spot(DRAW, i == 0 ? 4 : 5, 96)};
      Member[] members = new Member[2 + others.length];
      members[0] = new Member(11, -1, bow);
      members[1] = new Member(19, 7940, actor(102, 104, 124));
      System.arraycopy(others, 0, members, 2, others.length);
      clip.crowd.frames.add(new ReplayCrowd.Frame(1000 + i * 100, members));
    }
    return clip;
  }

  private static List<Shot> recover(ReplayClip clip) {
    return new ReplayBows(clip, PovProjectiles.paths(clip)).inferred.stream()
        .map(ReplayFlightIndex.Event::crowd).collect(java.util.stream.Collectors.toList());
  }

  @Test
  public void actualLaunchAndTravelHaveDifferentRules() {
    assertTrue(ReplayLaunch.held(DRAW));
    assertFalse(ReplayLaunch.held(FLY));
    assertEquals(FLY, ReplayLaunch.singleArrow(DRAW));
    assertEquals(-1, ReplayLaunch.singleArrow(FLY));
    assertEquals(-1, ReplayLaunch.singleArrow(SpotanimID.WINDBOLT_CASTING));
    assertTrue(ReplayLaunch.held(SpotanimID.BRONZE_ARROW_LAUNCH));
    assertEquals(
        SpotanimID.IRON_ARROW_TRAVEL, ReplayLaunch.singleArrow(SpotanimID.IRON_ARROW_LAUNCH));
  }

  @Test
  public void repeatedDrawProducesOneVisualArrowAndNoGameEvents() {
    var clip = aligned();
    for (int seek = 0; seek < 3; seek++) {
      var arrows = recover(clip);
      assertEquals(1, arrows.size());
      Shot s = arrows.get(0);
      assertEquals(1300, s.time);
      assertEquals(FLY, s.effect);
      assertEquals(19, s.target);
      assertEquals(100, s.fromX);
      assertEquals(99, s.fromY);
      assertEquals(102, s.toX);
      assertEquals(104, s.toY);
    }
    assertTrue(clip.crowd.shots.isEmpty());
    assertNull(clip.frames.get(0).state.shot);
    assertNull(clip.frames.get(0).state.hit);
  }

  @Test
  public void avoidsSecondTargetEvenIfOnlyOneFacesBack() {
    assertTrue(recover(aligned(new Member(20, 8000, actor(104, 109, 512)))).isEmpty());
    assertTrue(recover(aligned(new Member(21, -2, actor(102, 104, 124)))).isEmpty());
    assertTrue(recover(aligned(new Member(22, -2, actor(100, 99, 1149)))).isEmpty());
    var clip = aligned();
    clip.frames.get(0).state.actor = actor(104, 109, 0);
    assertTrue(recover(clip).isEmpty());
  }

  @Test
  public void limitOnEitherRosterCanHideAnAlternativeTarget() {
    var capped = new Member[ReplayCrowd.NPC_LIMIT - 1];
    for (int i = 0; i < capped.length; i++)
      capped[i] = new Member(100 + i, 7940, actor(94, 103, 0));
    assertTrue(recover(aligned(capped)).isEmpty());
  }

  @Test
  public void cancelledDrawTurnLossOfTargetOrCutAreNotShots() {
    var clip = aligned();
    clip.crowd.frames.get(0).members[0].actor.spots = null;
    assertTrue(recover(clip).isEmpty());
    clip = aligned();
    clip.crowd.frames.get(3).members[0].actor.yaw = 1024;
    assertTrue(recover(clip).isEmpty());
    clip = aligned();
    clip.crowd.frames.get(1).members[1].actor.yaw = 64;
    assertTrue(recover(clip).isEmpty());
    clip = aligned();
    clip.crowd.frames.get(3).members[1] = new Member(20, 7940, actor(102, 104, 124));
    assertTrue(recover(clip).isEmpty());
    clip = aligned();
    clip.sceneChanges.add(new ReplayClip.Location(1150, 0, 100, 100, null));
    assertTrue(recover(clip).isEmpty());
    clip = aligned();
    clip.crowd.frames.remove(3);
    assertTrue(recover(clip).isEmpty());
  }

  @Test
  public void recordedShotOwnsTimingAndEndsFittedArrow() {
    var clip = aligned();
    var shot = new Shot(1000, FLY, 250, 520, 100, 99, 102, 104).tracking(19);
    clip.crowd.shots.add(shot);
    var bows = new ReplayBows(clip, List.of());
    assertTrue(bows.inferred.isEmpty());
    var held = clip.crowd.frames.get(2).members[0].actor.spots[0];
    assertFalse(bows.released(held, 1249));
    assertTrue(bows.released(held, 1250));
    assertEquals(520, shot.duration);
    clip.crowd.shots.clear();
    var other = new KillCamRuntime.ShotData();
    other.id = FLY;
    other.delay = 1220;
    clip.frames.get(0).state.shot = other;
    assertTrue(recover(clip).isEmpty());
  }

  @Test
  public void partialRostersAndMeasuredTrajectoriesDisableInferences() {
    var clip = aligned();
    clip.publicTrack = true;
    assertTrue(recover(clip).isEmpty());
    clip.publicTrack = false;
    clip.fromRelay = true;
    assertTrue(recover(clip).isEmpty());
    clip.fromRelay = false;
    clip.pov = new PovTrack();
    for (int i = 0; i <= 4; i += 2)
      clip.pov
          .rows(PovTrack.PROJECTILE)
          .add(new PovTrack.Row(1240 + 20 * i, new int[] {3, FLY, i, 30, 8 * i, 0, 96, 1149}));
    assertTrue(recover(clip).isEmpty());
  }

  @Test
  public void directlyObservedArrowReplacesDrawAtFirstVisibleSample() {
    var clip = aligned();
    clip.pov = new PovTrack();
    for (int i = 0; i <= 8; i += 2) {
      clip.pov
          .rows(PovTrack.PROJECTILE)
          .add(
              new PovTrack.Row(
                  1240 + 20 * i,
                  new int[] {5, FLY, i, 8, 13 + 28 * i, -94 + 72 * i, 162 - 6 * i, 1149}));
    }
    var bows = new ReplayBows(clip, PovProjectiles.paths(clip));
    var held = clip.crowd.frames.get(2).members[0].actor.spots[0];
    assertFalse(bows.released(held, 1239));
    assertTrue(bows.released(held, 1240));
    assertTrue(bows.inferred.isEmpty());
  }
}
