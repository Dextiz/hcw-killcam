package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayFixture.DEATH;
import static se.sandr.killcam.ReplayFixture.pkSample;
import static se.sandr.killcam.ReplayFixture.sample;

import java.util.function.Consumer;
import org.junit.Test;
import se.sandr.killcam.KillCamRuntime.Sample;

public class ReplayMapLoadTest {
  private static ReplayRecorder load(int gap, Sample last) {
    var recorder = new ReplayRecorder();
    recorder.sample(0, last);
    recorder.sample(DEATH - gap, last);
    recorder.loading(DEATH - gap + 1);
    return recorder;
  }

  private static int start(ReplayRecorder recorder, Sample death) {
    assertTrue(recorder.sample(DEATH, death));
    recorder.confirm(DEATH + 1, DEATH);
    return recorder.finish(DEATH + ReplayClip.AFTER).availableFrom;
  }

  @Test public void repeatLoadsNeverExtendThreeSecondsFromLastObservation() {
    for (int gap : new int[]{3000, 3001}) {
      var recorder = load(gap, sample(DEATH - gap, 243));
      recorder.loading(DEATH - 10);
      assertEquals(gap == 3000 ? 0 : ReplayClip.BEFORE, start(recorder, sample(DEATH, 243)));
    }
  }

  @Test public void loadingAndZeroHpCannotConfirmADeath() {
    var recorder = load(400, sample(DEATH - 400, 243));
    assertFalse(recorder.localDeath(DEATH - 300, 300, "HCW Demo"));
    var zero = sample(DEATH - 161, 243);
    zero.state.hp = 0;
    assertFalse(recorder.sample(DEATH - 161, zero));
    assertFalse(recorder.recordingEvent());
    assertTrue(recorder.sample(DEATH, sample(DEATH, 243)));
    assertNull(recorder.finish(DEATH + ReplayClip.AFTER));
    recorder.confirm(DEATH + 5000, DEATH);
    assertEquals(0, recorder.finish(DEATH + 5000).availableFrom);
  }

  private static void reject(Consumer<Sample> change) {
    var death = sample(DEATH, 243);
    change.accept(death);
    assertEquals(ReplayClip.BEFORE, start(load(500, sample(DEATH - 500, 243)), death));
  }

  @Test public void unrelatedCharactersWorldsAndScenesNeverInheritHistory() {
    reject(s -> s.name = "Other");
    reject(s -> s.world++);
    reject(s -> s.revision++);
    reject(s -> s.plane++);
    reject(s -> s.state.actor.x += 25);
    reject(s -> s.state.actor.y -= 25);
    reject(s -> s.chunks = chunks(0, 0));
    reject(s -> { s.hcw = false; s.devCapture = true; });
    for (boolean reset : new boolean[]{true, false}) {
      var recorder = load(500, sample(DEATH - 500, 243));
      if (reset) recorder.reset();
      else recorder.leave(DEATH - 100);
      assertEquals(ReplayClip.BEFORE, start(recorder, sample(DEATH, 243)));
    }
  }

  @Test public void ironAndLocalRecordingsResumeOnlyWithinTheSameMode() {
    var last = sample(DEATH - 500, 243);
    var death = sample(DEATH, 243);
    last.hcw = death.hcw = false;
    last.kind = death.kind = ReplayDetails.HCIM;
    assertEquals(0, start(load(500, last), death));
    death.kind = ReplayDetails.HCGIM;
    assertEquals(ReplayClip.BEFORE, start(load(500, last), death));
    last.kind = death.kind = ReplayDetails.HCW;
    last.devCapture = death.devCapture = true;
    assertEquals(0, start(load(500, last), death));
  }

  private static int[] chunks(int dx, int dy) {
    int[] map = new int[25];
    for (int i = 0; i < map.length; i++) map[i] = ((100 + i / 5 + dx) << 14) | ((100 + i % 5 + dy) << 3);
    return map;
  }

  @Test public void instanceWindowsMustMatchWhereTheyOverlapAfterMovement() {
    var last = sample(DEATH - 500, 243);
    last.chunks = chunks(0, 0);
    var death = sample(DEATH, 243);
    death.state.actor.x += 8;
    death.state.actor.y -= 8;
    death.chunks = chunks(1, -1);
    assertEquals(0, start(load(500, last), death));
    death.chunks[7] ^= 2; // The same coordinates now refer to a rotated room.
    assertEquals(ReplayClip.BEFORE, start(load(500, last), death));
    death.chunks = null;
    assertEquals(ReplayClip.BEFORE, start(load(500, last), death));
  }

  @Test public void firstEventMayBeAPkAnnouncementBeforeRegularSamplingResumes() {
    var first = pkSample(DEATH, 243);
    var recorder = load(500, pkSample(DEATH - 500, 243));
    var pk = recorder.forkForPk(DEATH, first, "Mega Hard");
    assertNotNull(pk);
    assertEquals(0, pk.finish(DEATH + ReplayClip.AFTER).availableFrom);
    recorder = load(500, pkSample(DEATH - 500, 243));
    first.world++;
    assertNull(recorder.forkForPk(DEATH, first, "Mega Hard"));
    first.world--;
    assertNull(recorder.forkForPk(DEATH + 1, first, "Mega Hard"));
  }
}
