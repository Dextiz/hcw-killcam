package se.sandr.killcam;

import static org.junit.Assert.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class CaptureEventLifecycleTest {
  @Test public void overlappingPkAndSelfDeathDoNotShareConfirmationOrMetadata() {
    int death = ReplayFixture.DEATH;
    ReplayRecorder local = new ReplayRecorder();
    for (int time = 0; time < death; time += 100)
      local.sample(time, ReplayFixture.pkSample(time, 243));
    var announcement = ReplayFixture.pkSample(death, 243);
    announcement.pkVictimTotalLevel = 1676;
    ReplayRecorder pk = local.forkForPk(death, announcement, "Mega Hard");
    assertNotNull(pk);
    var self = ReplayFixture.sample(death, 243);
    self.bank = new LocalBankValue.Report(500, false);
    assertTrue(local.sample(death, self));
    for (int offset = 100; offset <= ReplayClip.AFTER; offset += 100) {
      local.sample(death + offset, ReplayFixture.sample(death + offset, 243));
      pk.sample(death + offset, ReplayFixture.pkSample(death + offset, 243));
    }
    assertNull(local.finish(death + ReplayClip.AFTER));
    ReplayClip pkClip = pk.finish(death + ReplayClip.AFTER);
    assertNotNull(pkClip);
    assertEquals("Mega Hard", pkClip.pkVictim);
    assertEquals(1676, pkClip.archiveTotalLevel);
    assertNull(pkClip.bank);
    local.confirm(death + ReplayClip.AFTER + 50, death);
    ReplayClip localClip = local.finish(death + ReplayClip.AFTER + 50);
    assertNotNull(localClip);
    assertNull(localClip.pkVictim);
    assertNotNull(localClip.bank);
    assertNull(local.finish(death + ReplayClip.AFTER + 100));
  }

  @Test public void rankLookupIsNotStartedBeforeConfirmationOrRepeated() {
    ReplayRecorder recorder = new ReplayRecorder();
    int death = ReplayFixture.DEATH;
    for (int time = 0; time <= death; time += 100) {
      var sample = ReplayFixture.sample(time, 243);
      sample.rich = true;
      if (sample.death) sample.stats = new ReplayStats(1676, 0, null, null, 0, 0);
      recorder.sample(time, sample);
    }
    AtomicInteger lookups = new AtomicInteger();
    java.util.function.Function<String, CompletableFuture<ReplayStats>> lookup = name -> {
      lookups.incrementAndGet();
      return CompletableFuture.completedFuture(null);
    };
    recorder.requestRanking(lookup);
    assertEquals(0, lookups.get());
    recorder.confirm(death + 10, death);
    recorder.requestRanking(lookup);
    recorder.requestRanking(lookup);
    assertEquals(1, lookups.get());
    recorder.reset();
    recorder.requestRanking(lookup);
    assertEquals(1, lookups.get());
  }
}
