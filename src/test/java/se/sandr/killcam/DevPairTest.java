package se.sandr.killcam;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import se.sandr.killcam.KillCamConfig.Display;
import se.sandr.killcam.RecentDeaths.Death;

public class DevPairTest {
  @Rule public TemporaryFolder temp = new TemporaryFolder();

  private Path dir() { return temp.getRoot().toPath(); }

  private DevPair pair(boolean record) {
    return new DevPair(dir(), record, "HCW Demo", "Test Viewer");
  }

  private static final class Screen implements ReplayEngine.Listener {
    final LinkedBlockingQueue<Death> messages = new LinkedBlockingQueue<>();
    final LinkedBlockingQueue<ReplayClip> playing = new LinkedBlockingQueue<>();
    final AtomicInteger sounds = new AtomicInteger();
    public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
      ReplayFixture.loadPlayer(assets);
      assets.ready();
    }
    public void open(int id, ReplayClip clip, boolean cached) { playing.add(clip); }
    public void newDeath(Death entry) { messages.add(entry); }
    public void frame(ReplayRaster source) {}
    public void end() {}
    public void death() { sounds.incrementAndGet(); }
    public void notice(String notice) {}
  }

  private ReplayEngine open(Screen screen, boolean record, boolean dev) {
    var worker = new ReplayEngine(screen, dev, KillCamRuntime::now, pair(record));
    var home = Filepath.Unchecked.getRooted(dir().resolve(record ? "record" : "watch"));
    worker.setRelayMode(null, null, false, new FavoriteReplays(() -> home));
    worker.filters(ReplayDetails.HCW, 0);
    worker.display(Display.CAMERA);
    worker.setClientRevision(243);
    worker.localPlayerName(record ? "HCW Demo" : "Test_Viewer");
    return worker;
  }

  @Test public void actualNormalWorldDeathReachesOtherProfileWithCameraAndManualPlay() throws Exception {
    var screen = new Screen();
    try (var viewer = open(screen, false, true); var sender = open(new Screen(), true, true)) {
      viewer.regularWorld(true);
      long start = KillCamRuntime.now() - 15000;
      for (int time = 0; time <= 14600; time += 100) {
        var sample = ReplayFixture.sample(time, 243);
        sample.world = 542;
        sample.rich = sample.devCapture = true;
        sample.hcw = false;
        assertTrue(sender.observe(start + time, sample));
      }
      Death next = screen.messages.poll(6, TimeUnit.SECONDS);
      assertNotNull(next);
      assertEquals(ReplayDetails.HCW, next.kind);
      assertEquals("hcw demo", next.player);
      assertEquals(next.id, viewer.inbox.first());
      assertEquals(1, screen.sounds.get());
      assertFalse(next.fromRelay);
      assertNull(next.ownerName);
      assertSame(next, viewer.visibleDeaths().get(0));
      assertFalse(viewer.automaticSharing());
      assertTrue(screen.playing.isEmpty());
      viewer.playRecentDeath(next.id);
      ReplayClip replay = screen.playing.poll(4, TimeUnit.SECONDS);
      assertNotNull(replay);
      assertTrue(replay.normalWorld && replay.test);
      assertFalse(ReplayCodec.eligibleForRelay(replay));
      assertTrue(replay.frames.stream().anyMatch(frame -> frame.state.hp == 0));
      assertTrue(screen.messages.isEmpty());
    }
  }

  private static Death entry(ReplayClip clip) throws Exception {
    return new Death(UUID.randomUUID(), clip, ReplayCodec.encodePrivate(clip), System.currentTimeMillis(),
        KillCamRuntime.now() + RecentDeaths.RETENTION_MS, true);
  }

  @Test public void roleAndBothIdentitiesAreRequiredAndDeliveryIsOnce() throws Exception {
    var send = pair(true);
    var watch = pair(false);
    var clip = ReplayFixture.clip(243);
    Death actual = entry(clip);
    watch.send(clip, actual);
    assertNull(watch.poll("test viewer", 243, 1000));
    clip.name = "Other";
    send.send(clip, entry(clip));
    assertNull(watch.poll("test viewer", 243, 1000));
    clip.name = "HCW Demo";
    send.send(clip, actual);
    assertNull(send.poll("test viewer", 243, 1000));
    assertNull(watch.poll("wrong", 243, 1000));
    assertNull(watch.poll(null, 243, 1000));
    Death received = watch.poll("test viewer", 243, 1000);
    assertNotNull(received);
    assertEquals(actual.id, received.id);
    assertArrayEquals(actual.data, received.data);
    assertNull(pair(false).poll("test viewer", 243, 1000));
    try (var files = Files.list(dir())) { assertEquals(0, files.count()); }
  }

  @Test public void hcwTestCommandGivesPopupEvenOnAnotherWorld() throws Exception {
    var screen = new Screen();
    try (var viewer = open(screen, false, true); var sender = open(new Screen(), true, true)) {
      viewer.regularWorld(false);
      viewer.display(Display.POPUP);
      long start = KillCamRuntime.now() - 15000;
      for (int time = 0; time <= 14600; time += 100) {
        var sample = ReplayFixture.sample(time, 243);
        sample.world = 302;
        sample.rich = sample.devCapture = true;
        sample.test = sample.death;
        sample.death = sample.hcw = false;
        assertTrue(sender.observe(start + time, sample));
      }
      var death = screen.messages.poll(5, TimeUnit.SECONDS);
      assertNotNull(death);
      assertTrue(death.pairedPreview);
      assertNotNull(screen.playing.poll(4, TimeUnit.SECONDS));
    }
  }

  @Test public void noTrafficInRegularBuildOrForUnconfirmedOrPkOrWrongRevision() throws Exception {
    var send = pair(true);
    var watch = pair(false);
    var pk = ReplayFixture.pkClip(243);
    pk.name = "HCW Demo";
    send.send(pk, entry(pk));
    var clip = ReplayFixture.clip(243);
    Death death = entry(clip);
    clip.unconfirmed = true;
    send.send(clip, death);
    assertNull(watch.poll("test viewer", 243, 1000));
    clip.unconfirmed = false;
    send.send(clip, death);
    assertNull(watch.poll("test viewer", 244, 1000));
    send.send(clip, death);
    var screen = new Screen();
    try (var ignored = open(screen, false, false)) {
      assertNull(screen.messages.poll(1250, TimeUnit.MILLISECONDS));
      assertNotNull(watch.poll("test viewer", 243, 1000));
    }
  }

  @Test public void recorderExpiresUnclaimedTransfersWhileTheOtherClientIsOffline() throws Exception {
    var send = pair(true);
    var clip = ReplayFixture.clip(243);
    Death stale = entry(clip), fresh = entry(clip);
    send.send(clip, stale);
    Path expired = dir().resolve(stale.id + ".preview");
    Path unrelated = Files.createFile(dir().resolve("other.preview"));
    var old = java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 120_000L);
    Files.setLastModifiedTime(expired, old);
    Files.setLastModifiedTime(unrelated, old);
    send.send(clip, fresh);
    assertNull(send.poll(null, 243, 1000));
    assertFalse(Files.exists(expired));
    assertTrue(Files.exists(unrelated));
    assertEquals(fresh.id, pair(false).poll("test viewer", 243, 1000).id);
  }
}
