package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplaySceneTransferTest.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import se.sandr.killcam.RecentDeaths.Death;

public class ReplayArchiveSceneTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();
  private long now = System.currentTimeMillis();

  private DownloadedReplays cache() {
    return new DownloadedReplays(() -> Filepath.Unchecked.getRooted(folder.getRoot().toPath()), () -> now);
  }

  private Death death(RealViewPacket packet, long id) throws IOException {
    return packet.entry(new UUID(0,id), packet.publicClip(), now-123, Long.MAX_VALUE, true);
  }

  private ReplayArchiveClient.Entry row(Death copy, String extension) throws IOException {
    var text = copy.id.getLeastSignificantBits()+"\t"+copy.receivedAt+"\t"+copy.revision+"\t0\t"
        +copy.displayName+"\t0\t-1"+extension+"\n";
    return ReplayArchiveClient.parsePage(text.getBytes(StandardCharsets.US_ASCII),
        ReplayArchiveClient.Order.NEWEST,null).get(0);
  }

  @Test public void upgradedViewerFetchesAdvertisedSceneOnceEvenWithCachedCamera() throws Exception {
    var cache = cache();
    var packet = RealViewPacket.received(upload(recording(),false,true));
    for (boolean wantCamera : new boolean[]{true,false}) {
      var wide = death(packet,wantCamera?24:25);
      var old = death(packet.compatible(),wide.id.getLeastSignificantBits());
      assertNotNull(old.playbackPov());
      long stamp = cache.save(old).downloadedAt;
      now += 80;
      var requests = new AtomicInteger();
      for (String extension : new String[]{"", "\t1", "\t1\t1", "\t1\t1"}) {
        var entry = row(old,extension);
        var shown = cache.getOrDownload(entry,Runnable::run,wantCamera,old,() -> {
          requests.incrementAndGet();
          return CompletableFuture.completedFuture(wide);
        }).join();
        boolean advertised = extension.length()==4;
        assertEquals(advertised?1:0,requests.get());
        assertArrayEquals(advertised?wide.playbackScene():null,shown.playbackScene());
        assertArrayEquals(wide.playbackPov(),shown.playbackPov());
      }
      var persisted = cache().load().stream().filter(e -> e.id.equals(old.id)).findFirst().get();
      assertEquals(stamp,persisted.downloadedAt);
      assertArrayEquals(wide.playbackScene(),cache().open(persisted).playbackScene());
    }
  }

  @Test public void samePublicTrackKeepsBothLayersWhicheverWasSavedFirst() throws Exception {
    var packet = RealViewPacket.received(upload(recording(),true,true));
    var map = RealViewPacket.saved(packet.base,null,packet.scene);
    for (boolean cameraFirst : new boolean[]{true,false}) {
      long id = cameraFirst ? 31 : 32;
      var local = death(cameraFirst?packet.compatible():map,id);
      var other = death(cameraFirst?map:packet.compatible(),id);
      var cache = cache();
      cache.save(local);
      var best = cache.localCopy(row(local,""),other);
      assertArrayEquals(packet.scene,best.playbackScene());
      assertArrayEquals(packet.companion,best.playbackPov());
      assertNotNull(cache.save(other));
      var saved=cache.open(local.id,row(local,""));
      assertArrayEquals(packet.scene,saved.playbackScene());
      assertArrayEquals(packet.companion,saved.playbackPov());
    }
  }

  @Test public void unavailableSceneDoesNotReplaceOrDiscardAPlayableCopy() throws Exception {
    var packet = RealViewPacket.received(upload(recording(),false,true));
    var old = death(packet.compatible(),41);
    var cache = cache();
    cache.save(old);
    var row = row(old,"\t1\t1");
    var other = death(packet,42);
    var failure = CompletableFuture.<Death>failedFuture(new IOException("Offline"));
    for (var reply : java.util.List.of(failure,CompletableFuture.completedFuture(other))) {
      var played = cache.getOrDownload(row,Runnable::run,false,() -> reply).join();
      assertArrayEquals(old.data,played.data);
      assertNull(played.playbackScene());
      assertArrayEquals(old.playbackPov(),played.playbackPov());
    }
    assertThrows(IOException.class,() -> row(old,"\t1\t2"));
  }
}
