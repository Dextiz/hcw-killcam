package se.sandr.killcam;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.runelite.client.hiscore.HiscoreSkill;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReplaySnapshotTest {
  @Rule public final TemporaryFolder files = new TemporaryFolder();

  private static ReplayStats stats(int total) {
    return new ReplayStats(total, 80, HiscoreSkill.MAGIC, null, 0, 0);
  }

  private static ReplayStats ranked(int total) {
    return new ReplayStats(total, 80, HiscoreSkill.ATTACK, HiscoreSkill.OBOR, 112, 43);
  }

  private static ReplayClip record(CompletableFuture<ReplayStats> ranking, boolean reset, boolean dev) {
    ReplayRecorder recorder = new ReplayRecorder();
    AtomicInteger lookups = new AtomicInteger();
    int marker = ReplayFixture.DEATH;
    for (int time = 0; time <= marker + ReplayClip.AFTER; time += 200) {
      var sample = ReplayFixture.sample(time, 243);
      sample.rich = true;
      sample.devCapture = dev;
      int total = time < marker || time == marker && !reset ? 1920 : 34;
      sample.levels = Replay12Test.stats(time == marker ? 0 : 58, 103, total);
      if (sample.death) sample.stats = stats(total);
      recorder.sample(time, sample);
      if (time == marker) {
        recorder.requestRanking(name -> { throw new AssertionError("unconfirmed event"); });
        recorder.confirm(time, time);
        for (int n = 0; n < 2; n++) recorder.requestRanking(name -> {
          lookups.incrementAndGet();
          return ranking;
        });
      }
    }
    assertEquals(dev ? 0 : 1, lookups.get());
    return recorder.finish(marker + ReplayClip.AFTER);
  }

  @Test public void reloadAfterResetRetainsTheOriginalTieWinnerAndRank() throws Exception {
    ReplayClip clip = record(CompletableFuture.completedFuture(ranked(1920)), false, false);
    byte[] data = ReplayCodec.encodePrivate(clip);
    var root = Filepath.Unchecked.getRooted(files.newFolder().toPath());
    var own = new RecentDeaths.Death(UUID.randomUUID(), clip, data, System.currentTimeMillis(), 0, true, true);
    var entry = new FavoriteReplays(() -> root).save(own);
    for (int i = 0; i < 3; i++) {
      var again = new FavoriteReplays(() -> root).open(entry);
      again.stats = stats(34);
      again.archiveTotalLevel = 34;
      var frozen = ReplayStats.forClip(again);
      assertEquals(1920, frozen.total);
      assertEquals(80, frozen.level);
      assertEquals(HiscoreSkill.MAGIC, frozen.skill);
      assertEquals(HiscoreSkill.OBOR, frozen.boss);
      assertEquals(112, frozen.kc);
      assertEquals(43, frozen.rank);
      assertEquals(0, again.levels.at(10_000).current(1));
      assertEquals(1920, again.levels.at(14000).total);
    }
  }

  @Test public void resetAtTheMarkerCannotErasePriorLevelsOrSupplyANewBoss() throws Exception {
    var clip = record(CompletableFuture.completedFuture(ranked(34)), true, false);
    var restored = ReplayCodec.decode(ReplayCodec.encodePrivate(clip));
    assertEquals(1920, ReplayStats.forClip(restored).total);
    assertNull(ReplayStats.forClip(restored).boss);
    assertEquals(0, restored.levels.at(10_000).current(1));
    assertEquals(1920, clip.archiveTotalLevel);
  }

  @Test public void deathMarkerWithResetAndPositiveSkillHpUsesOneOriginalProfile() throws Exception {
    var recorder = new ReplayRecorder();
    var original = Replay12Test.stats(58,103,1920);
    var restarted = Replay12Test.stats(20,1,34);
    int marker = ReplayFixture.DEATH;
    for (int time=0;time<=marker+ReplayClip.AFTER;time+=200) {
      var sample = ReplayFixture.sample(time,243);
      sample.rich = true;
      sample.levels = time < marker ? original : restarted;
      recorder.sample(time,sample);
    }
    recorder.confirm(marker+ReplayClip.AFTER,marker);
    var clip = recorder.finish(marker+ReplayClip.AFTER);
    var restored = ReplayCodec.decode(ReplayCodec.encodePrivate(clip));
    assertEquals(1920,restored.levels.at(10_000).total);
    assertEquals(0,restored.levels.at(10_000).current(1));
    assertEquals(103,restored.levels.at(10_000).current(0));
    assertEquals(58,original.current(1));
    assertEquals(20,restarted.current(1));
  }

  @Test public void staleSlowFailedAndLocalLookupsNeverBlockOrPatchTheFile() throws Exception {
    var late = new CompletableFuture<ReplayStats>();
    for (ReplayClip clip : new ReplayClip[]{
        record(CompletableFuture.completedFuture(ranked(34)), false, false),
        record(CompletableFuture.failedFuture(new IOException()), false, false),
        record(CompletableFuture.completedFuture(ranked(1920)), false, true),
        record(late, false, false)}) {
      late.complete(ranked(1920));
      var stored = ReplayStats.forClip(ReplayCodec.decode(ReplayCodec.encodePrivate(clip)));
      assertEquals(1920, stored.total);
      assertNull(stored.boss);
    }
  }

  @Test public void oldFilesAndPkVictimNeverImpersonateRecorder() throws Exception {
    ReplayClip clip = ReplayFixture.clip(243);
    assertNull(ReplayStats.forClip(clip));
    clip.archiveTotalLevel = 1300;
    assertEquals(1300, ReplayStats.forClip(clip).total);
    clip.pkVictim = "Other";
    assertNull(ReplayStats.forClip(clip));
    clip.levels.observe(0, Replay12Test.stats(50, 80, 1920));
    clip.levels.observe(12_000, Replay12Test.stats(50, 82, 1921));
    assertEquals(1920, ReplayStats.forClip(clip).total);
    var entry = new RecentDeaths.Death(UUID.randomUUID(), clip, new byte[1], 0, 1, true);
    assertEquals(1300, entry.filterTotal);
    assertEquals(1920, entry.stats.total);
  }

  @Test public void limitedSpaceRetainsAllTwentyFourSkillsAtDeathAndRejectsBadProfile() throws Exception {
    var clip = record(CompletableFuture.completedFuture(ranked(1920)), false, false);
    var details = new ReplayDetails(clip);
    byte[] inner = ReplayDetails.inner(ReplayCodec.encodePrivate(clip));
    int limit = inner.length + details.reserve();
    byte[] bytes = details.wrap(inner, false, limit);
    assertEquals(limit, bytes.length);
    var compact = ReplayCodec.decode(bytes);
    assertArrayEquals(clip.levels.at(10_000).levels, compact.levels.at(10_000).levels);
    assertEquals(0, compact.levels.at(0).current(1));
    assertEquals(43, ReplayStats.forClip(compact).rank);
    assertThrows(IOException.class, () -> details.wrap(inner, false, limit - 1));
    bytes[8] = 100;
    assertThrows(IOException.class, () -> ReplayCodec.decode(bytes));
    bytes[8] = 4;
    bytes[6] = 24;
    assertThrows(IOException.class, () -> ReplayCodec.decode(bytes));
  }
}
