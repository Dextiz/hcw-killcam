package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayPairTest.*;

import java.util.concurrent.TimeUnit;
import org.junit.Test;
import se.sandr.killcam.ReplayPairPlaybackTest.Viewer;

public class ReplayHealthTest {
  private static ReplayClip roundTrip(ReplayClip c, boolean shared) throws Exception {
    return ReplayCodec.decode(shared ? BattleReplayTest.send(c,80000) : ReplayCodec.encodePrivate(c));
  }

  private static void vitals(ReplayClip c, int time, int hp, int base) {
    c.pov.rows(PovTrack.VITAL).add(new PovTrack.Row(time,
        new int[]{hp,base,45,50,9900,1000,1,0,0,0,0,-1,-1,0,0,0}));
  }

  @Test public void splitCaptionsFollowTheLatestValidVitalsForEachPlayer() throws Exception {
    var pk = recording(true);
    var victim = recording(false);
    vitals(pk, 2920, 61, 50);
    vitals(victim, 0, 42, 50);
    vitals(victim, 2920, 18, 50);
    vitals(victim, 10000, 18, 50);
    try (var v = new Viewer()) {
      v.engine.playHistoryDeath(entry(pk, 3000), 243);
      int id = v.await(false, 5, -1).id;
      v.engine.control(id, 't', 2940, 0);
      v.await(false, 4, 2940);
      var request = v.requests.poll(5, TimeUnit.SECONDS);
      assertNotNull(request);
      request.accept(entry(victim,3500));
      assertNotNull(v.paired.poll(5, TimeUnit.SECONDS));
      v.engine.control(id, 'v', ReplayPlayback.SPLIT_SCREEN, 0);
      int[] times = {2940, 10000, 2900, 2940};
      for (int i = 0; i < times.length; i++) {
        int time = times[i];
        if (i > 0) v.engine.control(id, 't', time, 0);
        var focus = v.await(false, 4, time);
        var other = v.companions.poll(5, TimeUnit.SECONDS);
        assertNotNull(other);
        assertEquals(time, other.time);
        assertEquals(time == 2940 ? 61 : 42, focus.hp);
        assertEquals(time == 2940 ? 18 : time == 2900 ? 42 : 0, other.hp);
        v.paint();
      }
    }
  }

  @Test public void newerWorldSampleSupersedesVitalAndEmptyOrInvalidVitalFallsBack() {
    var c = recording(false);
    vitals(c, 2920, 18, 50);
    vitals(c, 2941, 237, 0);
    c.pov.rows(PovTrack.VITAL).add(new PovTrack.Row(2960, PovTrack.NONE));
    var r = new ReplayRaster(c.pov);
    var scene = new ReplayScene(c);
    var playback = new ReplayPlayback(c, 0);
    for (int time : new int[]{2900,2940,2950,2960,3000,2940}) {
      scene.renderPixels(r, 1, time, playback);
      assertEquals(time == 2940 || time == 3000 ? 18 : 42, r.header.getShort(8));
      assertEquals(50, r.header.getShort(10));
    }
  }

  @Test public void orbAndSkillsUseTheSameFrameWithoutChangingTheRecordedChannels() {
    var c = recording(false);
    c.levels.observe(0, Replay12Test.stats(42,80,1920));
    vitals(c, 2920, 61, 50);
    vitals(c, 10000, 18, 50);
    for (int time : new int[]{2940,3000,10000,2940}) {
      int hp = time == 2940 ? 61 : time == 3000 ? 18 : 0;
      var frame = c.pov.sample(time);
      frame.syncHealth(c);
      assertEquals(hp, frame.at(PovTrack.VITAL)[0]);
      assertEquals(45, frame.at(PovTrack.VITAL)[2]);
      assertEquals(hp, c.displayLevels(time).current(1));
    }
    assertEquals(18, c.pov.at(PovTrack.VITAL,10000)[0]);
    assertEquals(61, c.pov.at(PovTrack.VITAL,3000)[0]);
    assertEquals(42, c.levels.at(10000).current(1));
  }

  @Test public void hpLevelUpAndBoostUseTheRecordedBaseEvenIfCurrentHpIsUnchanged() {
    var c = recording(false);
    var skills = Replay12Test.stats(42,80,1920);
    skills.levels[2] = 50;
    c.levels.observe(0,skills);
    vitals(c,2920,42,51);
    vitals(c,2940,61,51);
    for (int time : new int[]{2900,2930,2940,2900}) {
      var shown = c.displayLevels(time);
      assertEquals(time == 2940 ? 61 : 42,shown.current(1));
      assertEquals(time >= 2920 ? 51 : 50,shown.base(1));
      assertEquals(1920,shown.total);
    }
    assertEquals(50,skills.base(1));
    assertEquals(42,skills.current(1));
  }

  @Test public void unrelatedOrbUpdatesCannotUndoARecordedKnockoutWithALateHit() {
    for (boolean pk : new boolean[]{true,false}) {
      var c = recording(pk);
      int at = c.eventTime();
      int index = c.frameAt(at);
      var f = c.frames.get(index);
      var hit = ReplayClip.snapshot(f.state,pk ? 18 : 0,true,false);
      hit.hit = new int[]{0,18};
      c.frames.add(index+1,new ReplayClip.Frame(at+1,f.look,hit));
      vitals(c,at+20,18,50);
      vitals(c,at+60,pk ? 18 : 0,50);
      var restored = ReplayClip.snapshot(f.state,50,true,true);
      c.frames.add(index+2,new ReplayClip.Frame(at+75,f.look,restored));
      for (int time : new int[]{at+1,at+20,at+59,at+60,at+75,at+20}) {
        int expected = time == at+75 ? 50 : pk ? 18 : 0;
        assertEquals(expected,c.healthAt(time).hp);
        if (time == at+1) continue;
        var frame = c.pov.sample(time);
        frame.syncHealth(c);
        assertEquals(expected,frame.at(PovTrack.VITAL)[0]);
      }
    }
  }

  private static ReplayClip record(boolean staleAtDeath, int... changes) {
    var recorder = new ReplayRecorder();
    int end = ReplayFixture.DEATH;
    for (int t = 0; t <= end + ReplayClip.AFTER; t += 100) {
      var s = ReplayFixture.sample(t, 243);
      s.rich = true;
      s.name = "Clip Tester";
      s.state.npc = null;
      s.state.shot = null;
      s.state.hit = null;
      s.state.hp = t < end ? 18 : 0;
      s.levels = Replay12Test.stats(s.state.hp,80,1920);
      if (t <= end) {
        s.crowd = ReplayFixture.pkSample(t,243).crowd;
        s.crowd[0].actor.playerBar = 16;
      } else s.crowd = new ReplayCrowd.Observation[0];
      recorder.sample(t,s);
      if (t == end && staleAtDeath) {
        var h = ReplayFixture.sample(t,243);
        h.rich = true;
        h.name = s.name;
        h.death = false;
        h.state.hp = 18;
        h.state.npc = null;
        h.state.hit = new int[]{0,18};
        h.levels = Replay12Test.stats(18,80,1920);
        h.crowd = s.crowd;
        recorder.sample(t,h);
        assertEquals(18, h.state.hp);
      }
      if (t == end - 500) for (int i = 0; i < changes.length; i += 2) {
        int at = t + changes[i];
        var h = ReplayFixture.sample(at,243);
        h.rich = true;
        h.name = s.name;
        h.state.npc = null;
        h.crowd = ReplayFixture.pkSample(at,243).crowd;
        h.crowd[0].actor.playerBar = changes[i+1];
        if (changes[i+1] < 16) {
          h.state.hitPlayer = 25;
          h.state.hit = new int[]{0, i == 0 ? 7 : 9};
        }
        h.levels = s.levels;
        recorder.sample(at,h);
      }
    }
    recorder.nameKiller(end, "Clip Tester", "Mega Hard");
    assertTrue(recorder.confirm(end,end));
    return recorder.finish(end + ReplayClip.AFTER);
  }

  @Test public void lateHitAtTheSameMillisecondPreservesDeathAndDamage() throws Exception {
    var original = record(true);
    for (boolean shared : new boolean[]{true,false}) {
      var c = roundTrip(original, shared);
      int time = c.eventTime();
      var last = c.frames.get(c.frameAt(time));
      assertEquals(0, last.state.hp);
      assertEquals(0, c.levels.at(time).current(1));
      assertEquals(18, last.state.hit[1]);
      assertEquals(18, c.frames.get(c.frameAt(time-1)).state.hp);
    }
  }

  private static int bar(ReplayClip c, int at) {
    var f = c.crowd.frames.get(c.crowd.frameAt(at));
    return f.members[0].actor.barAt(at - f.time);
  }

  @Test public void excessChangesDoNotConsumeLaterRosterSlots() throws Exception {
    var changes = new int[60];
    for (int i = 0; i < changes.length; i += 2) {
      changes[i] = i + 1;
      changes[i+1] = i % 4 == 0 ? 9 : 6;
    }
    var original = record(false, changes);
    assertTrue(original.crowd.frames.size() <= ReplayCrowd.MAX_SNAPSHOTS);
    for (boolean shared : new boolean[]{true,false}) {
      var clip = roundTrip(original, shared);
      assertEquals(16, bar(clip, 9600));
      assertEquals(16, bar(clip, 10000));
      assertEquals(0, clip.crowd.frames.get(clip.crowd.frameAt(10100)).members.length);
    }
  }

  @Test public void preservesMultipleMeasuredBarChangesInsideOnePoseWithoutInventingHitpoints() throws Exception {
    for (boolean shared : new boolean[]{true,false}) {
      var hits = roundTrip(record(false,20,9,60,0), shared);
      assertEquals(16, bar(hits,9519));
      assertEquals(9, bar(hits,9520));
      assertEquals(9, bar(hits,9559));
      assertEquals(0, bar(hits,9560));
      assertEquals(2, hits.frames.stream().filter(f -> f.state.hitPlayer >= 0).count());
      assertTrue(hits.crowd.frames.size() <= ReplayCrowd.MAX_SNAPSHOTS);
      var removed = roundTrip(record(false,40,-1), shared);
      assertEquals(16, bar(removed,9539));
      assertEquals(-1, bar(removed,9540));
      var healed = roundTrip(record(false,40,27), shared);
      assertEquals(16, bar(healed,9539));
      assertEquals(27, bar(healed,9540));
    }
  }
}
