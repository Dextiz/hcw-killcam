package se.sandr.killcam;

import static org.junit.Assert.*;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReplayRetentionTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();
  private final long now = System.currentTimeMillis();
  private static final long WEEK = TimeUnit.DAYS.toMillis(7);

  private FavoriteReplays restart() {
    return new FavoriteReplays(() -> Filepath.Unchecked.getRooted(folder.getRoot().toPath()));
  }

  private RecentDeaths.Death entry() throws Exception {
    byte[] data = ReplayCodec.encodeForRelay(ReplayFixture.clip(243),true);
    ReplayClip clip = ReplayCodec.decode(data);
    clip.fromRelay = true;
    return new RecentDeaths.Death(new UUID(0,42),clip,data,now,0,true);
  }

  @Test public void starredUntilExplicitRemovalEvenAfterRestart() throws Exception {
    var saved = restart().save(entry());
    var after = restart();
    long nextYear = now + 52*WEEK;
    assertFalse(after.prune(nextYear));
    var reopened = after.load(nextYear).get(0);
    assertTrue(reopened.starred);
    assertEquals(saved.displayName,after.open(reopened).deceased());
    assertTrue(ReplayHistoryPanel.unstarWarning(reopened,nextYear).contains("delete your local copy now"));
    after.setStarred(reopened,false,nextYear);
    assertTrue(restart().load(nextYear).isEmpty());
  }

  @Test public void unstarEarlyRestarThenExpireAtOriginalDeadline() throws Exception {
    var star = restart().save(entry());
    assertTrue(ReplayHistoryPanel.unstarWarning(star,now).contains("7 days"));
    restart().setStarred(star,false,now+1);
    var reopened = restart().load(now+WEEK-1).get(0);
    assertFalse(reopened.starred);
    assertEquals(star.displayName,restart().open(reopened).deceased());
    restart().setStarred(reopened,true,now+WEEK-1);
    assertTrue(restart().load(now+WEEK-1).get(0).starred);
    restart().setStarred(reopened,false,now+WEEK-1);
    assertFalse(restart().prune(now+WEEK-1));
    assertTrue(restart().prune(now+WEEK));
    assertTrue(restart().load(now+WEEK).isEmpty());
  }

  @Test public void allIncomingReplaysRemainOnDiskAndNoSecondDownload() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var cache = new DownloadedReplays(()->root, ()->now);
    var live = entry();
    var clip = ReplayCodec.decode(live.data);
    clip.fromRelay = true;
    live.estimatedTime = true;
    cache.save(live);
    for (int i=1;i<=512;i++)
      cache.save(new RecentDeaths.Death(new UUID(0,42+i),clip,live.data,now,0,true));
    var fresh = new DownloadedReplays(()->root, ()->now+WEEK-1);
    assertEquals(513,fresh.load().size());
    var remote = new ReplayArchiveClient.Entry(42,now-3000,live.displayName,243,false,0,-1);
    var online = new DownloadedReplays(()->root, ()->now+5000);
    var replay = online.getOrDownload(remote,Runnable::run,()->{
      throw new AssertionError("Incoming replay was already saved");
    }).get(5,TimeUnit.SECONDS);
    assertArrayEquals(live.data,replay.data);
    assertTrue(new DownloadedReplays(()->root, ()->now+WEEK).load().isEmpty());
  }
}
