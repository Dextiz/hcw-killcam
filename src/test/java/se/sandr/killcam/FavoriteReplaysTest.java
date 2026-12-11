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
    assertTrue(saved.get(0).pk);
    ReplayClip played = reopened.open(saved.get(0));
    assertEquals(243, played.revision);
    assertEquals("Mega Hard", played.pkVictim);

    reopened.remove(saved.get(0));
    assertTrue(new FavoriteReplays(() -> root).load().isEmpty());
    assertFalse(root.join("saved-replays", recent.receivedAt + "_" + recent.id + ".meta").exists());
  }

  @Test public void listingDoesNotDecodeFavoritesAndLegacyFilesGetALabelOnPlay() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    FavoriteReplays favorites = new FavoriteReplays(() -> root);
    Filepath saved = root.joinSegment("saved-replays");
    saved.createDirectories();
    for (int i = 0; i < 80; i++)
      saved.joinSegment(i + "_" + UUID.randomUUID() + ".hcw").write(new byte[] {11});
    String basename = "100_" + UUID.randomUUID();
    ReplayClip clip = ReplayFixture.pkClip(243);
    saved.joinSegment(basename + ".hcw").write(ReplayCodec.encodeForRelay(clip, true));

    var listed = favorites.load();
    assertEquals(81, listed.size());
    assertNull(listed.get(0).displayName);
    assertFalse(saved.joinSegment(basename + ".meta").exists());
    assertEquals("Mega Hard", favorites.open(listed.get(0)).deceased());
    assertThrows(java.io.IOException.class, () -> favorites.open(listed.get(1)));
    var labelled = favorites.load().get(0);
    assertEquals("Mega Hard", labelled.displayName);
    assertTrue(labelled.pk);
  }
}
