package se.sandr.killcam;

import static net.runelite.api.gameval.SoundEffectID.*;
import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.*;
import static se.sandr.killcam.ReplayPlayback.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import se.sandr.killcam.KillCamConfig.ReplayStyle;
import se.sandr.killcam.ReplayPairPlaybackTest.Viewer;

public class EntranaDemoTest {
  @Test public void bothTracksKeepTheDuelAndItsSoundCues() throws Exception {
    ReplayClip pk = ReplayDemo.ENTRANA.load(245), death = ReplayDemo.deathCam(pk);
    assertEquals("Ash Scout", pk.name);
    assertEquals(pk.pkVictim, death.name);
    assertNull(death.pkVictim);
    assertEquals(40, pk.frames.get(0).state.hp);
    assertEquals(99, death.frames.get(0).state.hp);
    assertEquals(1, pk.frames.get(pk.frameAt(3400)).state.hp);
    assertEquals(0, death.frames.get(death.frameAt(10000)).state.hp);
    assertEquals(12695, pk.pov.at(BAG, 9399)[0]);
    assertEquals(12697, pk.pov.at(BAG, 9400)[0]);
    for (var clip : List.of(pk, death)) {
      assertTrue(clip.test && !clip.fromRelay && clip.hasRealView());
      assertFalse(ReplayCodec.eligibleForRelay(clip));
      assertEquals(245, clip.revision);
      assertEquals(2852, clip.origin.x);
      assertEquals(clip == pk ? 3348 : 3349, clip.origin.y);
      assertEquals(10638, clip.arena.frames.get(0).snapshot.props.get(0).key.id);
      for (var look : clip.looks) {
        assertEquals(2048 + 21295, look.slots[1]);
        assertEquals(2048 + 4718, look.slots[3]);
      }
      assertTrue(clip.pov.total(POINTER) > 180);
      var times = new ArrayList<Integer>();
      var hits = new ArrayList<Integer>();
      for (var f : clip.frames) {
        if (f.state.hit == null) continue;
        times.add(f.time);
        hits.add(f.state.hit[1]);
      }
      assertEquals(List.of(3400, 5800, 7600, 10000), times);
      assertEquals(List.of(39, 0, 0, 99), hits);
      var sounds = new ArrayList<Integer>();
      for (var row : clip.pov.rows(SOUND)) {
        if (row.v[0] == DRINK) assertEquals(9400, row.t);
        sounds.add(row.v[0]);
      }
      assertEquals(List.of(DHAROK_AXE_SLASH, HUMAN_HIT, DHAROK_AXE_CRUSH, HUMAN_BLOCK_1,
          DHAROK_AXE_SLASH, HUMAN_BLOCK_1, DRINK, DHAROK_AXE_CRUSH, HUMAN_HIT2), sounds);
    }
  }

  @Test public void allFourViewsUseOneLocalDemoAndOneSoundTrackAtATime() throws Exception {
    try (var v = new Viewer()) {
      v.window.setReplayArea(100);
      v.window.setReplayVolume(true, 36);
      var viewed = new ArrayList<java.util.UUID>();
      v.window.onViewed(viewed::add);
      v.engine.playDemo(ReplayDemo.ENTRANA, 243);
      int id = v.await(false, 5, -1).id;
      v.engine.control(id, 't', 10417, 0);
      assertEquals(1, v.await(false, 4, 10417).hp);
      assertNotNull(v.paired.poll(5, TimeUnit.SECONDS));
      var primary = v.window.effects();
      assertNotNull(primary);
      v.click(150);
      assertEquals(0, v.await(true, 4, 10417).hp);
      var alternate = v.window.effects();
      assertNotSame(primary, alternate);
      assertNotNull(alternate);
      v.click(260);
      assertEquals(0, v.await(true, 2, 10417).hp);
      v.click(50);
      assertEquals(1, v.await(false, 4, 10417).hp);
      var current = v.window.effects();
      v.engine.filters(0, 0);
      v.click(357);
      var split = v.await(false, 4, 10417);
      assertTrue(split.split);
      assertEquals(1, split.hp);
      var other = v.companions.poll(5, TimeUnit.SECONDS);
      assertNotNull(other);
      assertEquals(0, other.hp);
      assertEquals(split.time, other.time);
      v.paint();
      assertSame(current, v.window.effects());
      assertEquals(36, v.window.replayVolume());
      assertEquals(List.of(DEATH_CAM, REPLAY_3D, PK_CAM, SPLIT_SCREEN), v.commands);
      assertEquals(List.of(ReplayDemo.ENTRANA.id()), viewed);
      assertTrue(v.requests.isEmpty());
      assertFalse(v.engine.hasRecentDeaths());
      assertNull(v.engine.archive());
      assertEquals(0, v.alerts.get());
      assertEquals(0, v.links.get());
      assertEquals(1, v.opens.get());
    }
  }

  @Test public void startingIn3dOnlyDefersTheOtherCameraUntilAllowed() throws Exception {
    try (var v = new Viewer()) {
      v.window.setReplayStyle(ReplayStyle.REPLAY_3D_ONLY);
      v.engine.playDemo(ReplayDemo.ENTRANA, 243);
      int id = v.await(false, 3, -1).id;
      v.engine.control(id, 't', 6200, 0);
      v.await(false, 2, 6200);
      assertTrue(v.paired.isEmpty());
      v.window.setReplayStyle(ReplayStyle.BOTH);
      assertNotNull(v.paired.poll(5, TimeUnit.SECONDS));
      assertTrue(v.requests.isEmpty());
    }
  }
}
