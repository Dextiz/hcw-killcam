package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.UUID;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class FavoriteReplaysTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();

  @Test public void keepsStarredReplaysAcrossRestartsUntilUnstarred() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    FavoriteReplays first = new FavoriteReplays(() -> root);
    assertTrue(first.load().isEmpty());
    ReplayClip clip = ReplayFixture.pkClip(243);
    clip.bank = null;
    byte[] data = ReplayCodec.encodeForRelay(clip, true);
    var recent = new RecentDeaths.Death(UUID.randomUUID(), clip, data, 123_456, 0, true);
    first.save(recent);
    first.save(recent);
    root.join("saved-replays", "123_456.hcw").write(new byte[] {11});

    FavoriteReplays reopened = new FavoriteReplays(() -> root);
    var saved = reopened.load();
    assertEquals(1, saved.size());
    assertEquals(recent.id, saved.get(0).id);
    assertEquals("Mega Hard", saved.get(0).displayName);
    assertEquals(243, saved.get(0).revision);
    assertEquals(Long.MAX_VALUE, saved.get(0).expiresAt);
    assertArrayEquals(data, saved.get(0).data);

    reopened.remove(saved.get(0));
    assertTrue(new FavoriteReplays(() -> root).load().isEmpty());
  }
}
