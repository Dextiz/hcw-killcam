package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.BitSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.runelite.client.util.Filepath;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReplaySceneTransferTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();

  static ReplayRelay.Capabilities caps(boolean wide) {
    var response = new Response.Builder().request(new Request.Builder().url("https://relay.example.test/").build())
        .protocol(Protocol.HTTP_1_1).code(204).message("OK")
        .header("HCW-PK", "1").header(ReplayRelay.RICH, "1").header(ReplayRelay.ITEMS, "1")
        .header(ReplayNames.HEADER, ReplayNames.WEEK).header(ReplayDetails.HEADER, "7")
        .header(ReplayPrecision.HEADER, "1").header(ReplayPrecision.BARS_HEADER, "1")
        .header(ReplayCodec.BATTLE_HEADER, "80000").header(RealViewPacket.HEADER, "1");
    if (wide) response.header("HCW-Scene", "1");
    return new ReplayRelay.Capabilities(response.build());
  }

  static byte[] payload(ReplayUpload upload) throws Exception {
    var field = ReplayUpload.class.getDeclaredField("bytes");
    field.setAccessible(true);
    return (byte[]) field.get(upload);
  }

  static ReplayClip recording() {
    var clip = ReplayFixture.clip(243);
    clip.rich = clip.localMotion = true;
    clip.names.remember(27, "Bystander");
    clip.pov = RealViewPacketTest.view();
    var map = new ReplayInstance(clip.origin.x, clip.origin.y, 1, new BitSet());
    map.bridges.set((clip.origin.x - map.x) * map.side + clip.origin.y - map.y);
    for (int z = 0; z < 4; z++) {
      for (int i = 0; i < 81; i++)
        map.chunks[z][i] = (3 - z) << 24 | (214 + i / 9) << 14 | (712 + i % 9) << 3 | (i & 3) << 1;
      map.heights[z] = new short[73 * 73];
      for (int i = 0; i < 73 * 73; i++) map.heights[z][i] = (short)(400 * z + i / 73 + i % 73);
    }
    map.copyLegacy();
    clip.origin = new ReplayClip.Location(0, 1, clip.origin.x, clip.origin.y, map.legacy, map);
    for (int tile : new int[]{0, 58, 1740, 3422, 3480})
      clip.loot.drops.add(new ReplayLoot.Drop(tile, 995, 91000L + tile, 130, 8000));
    clip.loot.finish();
    return clip;
  }

  static byte[] upload(ReplayClip clip, boolean late, boolean wide) throws Exception {
    var known = caps(wide);
    var upload = ReplayUpload.prepare(clip, 3, 5, late ? null : known);
    upload.begin(0);
    if (late) assertEquals(ReplayUpload.Action.WAIT, upload.next(null, 5));
    assertEquals(ReplayUpload.Action.SEND, upload.next(known, 10));
    return payload(upload);
  }

  @Test public void wideReplayMatchesLocalFromCaptureThroughThePlaybackWorker() throws Exception {
    var source = recording();
    for (boolean late : new boolean[]{true, false}) {
      var packet = RealViewPacket.received(upload(source, late, true));
      var copy = ReplayArchiveClient.decodePublic(packet);
      assertTrue(copy.names.empty());
      assertEquals(0, PovTrack.playable(packet.companion, packet.base).total(PovTrack.DOTS));
      assertNotNull(copy.origin.instance);
      assertArrayEquals(source.origin.instance.chunks, copy.origin.instance.chunks);
      assertArrayEquals(source.origin.instance.heights, copy.origin.instance.heights);
      assertEquals(source.origin.instance.bridges, copy.origin.instance.bridges);
      assertEquals(5, copy.loot.drops.size());
      for (int i = 0; i < 5; i++) {
        var item = copy.loot.drops.get(i);
        assertEquals(source.loot.drops.get(i).tile, item.tile);
        assertEquals(91000L + item.tile, item.amount);
        assertTrue(item.visible(7999));
        assertFalse(item.visible(8000));
      }
      var viewer = new ReplayLayerTest.Viewer();
      var death = packet.entry(UUID.randomUUID(), copy, 123, Long.MAX_VALUE, true);
      assertNull(death.localPlanes);
      try (var engine = new ReplayEngine(viewer)) {
        engine.setClientRevision(243);
        engine.playHistoryDeath(death, 243);
        var map = viewer.requested.get(5, TimeUnit.SECONDS).maps[0];
        var local = new ReplayScene(source).assets().maps[0];
        assertArrayEquals(local.tiles, map.tiles);
        assertArrayEquals(local.bridgeTiles, map.bridgeTiles);
        assertEquals(local.lowerPlanes, map.lowerPlanes);
      }
    }
  }

  @Test public void savingAndReopeningPublicReplaysPreservesTheSceneAndTheCamera() throws Exception {
    long now = System.currentTimeMillis();
    var packet = RealViewPacket.received(upload(recording(), false, true));
    var death = packet.entry(new UUID(0, 27), packet.publicClip(), now, Long.MAX_VALUE, true);
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var cache = new DownloadedReplays(() -> root, () -> now);
    var entry = cache.save(death);
    assertNotNull(entry);
    var cached = new DownloadedReplays(() -> root, () -> now).open(entry);
    assertArrayEquals(packet.scene, cached.playbackScene());
    assertArrayEquals(packet.companion, cached.playbackPov());
    var favorite = new FavoriteReplays(() -> root).save(cached);
    var saved = new FavoriteReplays(() -> root);
    assertEquals(5, saved.open(favorite).loot.drops.size());
    var shared = saved.openShared(favorite);
    assertArrayEquals(packet.scene, shared.playbackScene());
    assertArrayEquals(packet.companion, shared.playbackPov());
    assertThrows(IOException.class, () -> saved.openForSharing(favorite));
    root.join("saved-replays", death.basename() + ".planes").write(new byte[]{1, 2, 3});
    assertNull(saved.openShared(favorite).playbackScene());
    assertArrayEquals(packet.companion, saved.openShared(favorite).playbackPov());
  }

  @Test public void brokenOptionalLayerOnlyRemovesThatLayerOnPlayback() throws Exception {
    byte[] good = upload(recording(), false, true);
    var full = RealViewPacket.received(good);
    byte[] map = good.clone(), camera = good.clone(), base = good.clone();
    map[map.length - 1] ^= 1;
    camera[camera.length - full.scene.length - 1] ^= 1;
    base[base.length - full.scene.length - full.companion.length - 1] ^= 1;
    for (byte[] bad : new byte[][]{map, camera, base})
      assertThrows(IOException.class, () -> RealViewPacket.forUpload(bad, true, true));
    var noMap = RealViewPacket.received(map);
    assertNull(noMap.scene);
    assertArrayEquals(full.companion, noMap.companion);
    assertEquals(1, noMap.publicClip().loot.drops.size());
    var noCamera = RealViewPacket.received(camera);
    assertNull(noCamera.companion);
    assertArrayEquals(full.scene, noCamera.scene);
    assertEquals(5, noCamera.publicClip().loot.drops.size());
    assertThrows(IOException.class, () -> RealViewPacket.received(base));
  }

  @Test public void rejectsWrongTrackWrongVisibilityAndBrokenWorldBeforeUpload() throws Exception {
    var source = recording();
    byte[] wire = upload(source, false, true);
    var packet = RealViewPacket.forUpload(wire, true, true);
    assertThrows(IOException.class, () -> RealViewPacket.forUpload(wire, true));
    assertThrows(IOException.class, () -> RealViewPacket.forUpload(wire, false, true));
    byte[] local = ReplayCodec.encodePrivate(source);
    byte[] privateMap = SavedInstances.encode(source, packet.base);
    assertThrows(IOException.class, () -> RealViewPacket.forUpload(
        RealViewPacket.join(packet.base, packet.companion, privateMap), true, true));
    assertThrows(IOException.class, () -> RealViewPacket.forUpload(
        RealViewPacket.join(local, null, packet.scene), true, true));
    assertThrows(IOException.class, () -> RealViewPacket.forUpload(
        RealViewPacket.join(packet.base, source.pov.encode(packet.base), packet.scene), true, true));
    assertFalse(SavedInstances.restore(source, packet.base, packet.scene));
    assertNull(SavedInstances.encodeShared(packet.publicClip(), packet.base));
    for (int offset : new int[]{4, 8, 12, 16, 20, 24, wire.length - 4}) {
      byte[] bad = wire.clone();
      ByteBuffer.wrap(bad).putInt(offset, Integer.MAX_VALUE);
      assertThrows(IOException.class, () -> RealViewPacket.forUpload(bad, true, true));
    }
    source.loot.drops.get(0).end--;
    byte[] conflict = SavedInstances.encodeShared(source, packet.base);
    assertThrows(IOException.class, () -> RealViewPacket.forUpload(
        RealViewPacket.join(packet.base, null, conflict), true, true));
    assertThrows(IOException.class, () -> RealViewPacket.read(new byte[RealViewPacket.MAX_PACKET + 1]));
  }

  @Test public void rejectedExpansionRetriesWithTheExactOlderPublicPacket() throws Exception {
    var source = recording();
    var upload = ReplayUpload.prepare(source, 3, 5, caps(true));
    assertTrue(RealViewPacket.expanded(payload(upload)));
    assertEquals(ReplayUpload.Action.SEND, upload.response(413));
    assertArrayEquals(upload(source, false, false), payload(upload));
    assertEquals(ReplayUpload.Action.SEND, upload.response(413));
    assertNull(RealViewPacket.read(payload(upload)).companion);
  }

  static byte[] largePacket() throws Exception {
    return upload(largeRecording(), false, true);
  }

  static ReplayClip largeRecording() {
    var source = recording();
    var rng = new java.util.Random(478);
    for (int i = 0; i <= 3; i++) {
      var loc = i == 0 ? source.origin : recording().origin;
      for (short[] level : loc.instance.heights)
        for (int j = 0; j < level.length; j++) level[j] = (short)rng.nextInt();
      if (i > 0) source.sceneChanges.add(new ReplayClip.Location(
          ReplayClip.BEFORE + i * 500, loc.plane, loc.x, loc.y, loc.chunks, loc.instance));
    }
    return source;
  }

  @Test public void oversizedReplaysCannotMultiplyTheMemoryBudgetForRecentDeaths() throws Exception {
    var history = new RecentDeaths();
    var own = recording();
    var local = history.remember(own, ReplayCodec.encodePrivate(own), 1, Long.MAX_VALUE, true);
    var packet = RealViewPacket.received(largePacket());
    int bytes = packet.base.length + packet.scene.length + packet.companion.length;
    int limit = 512 * ReplayCodec.LIMIT / bytes;
    assertTrue(limit < 511);
    for (int i = 0; i <= limit; i++)
      history.remember(packet.entry(new UUID(0, i + 1), packet.publicClip(), i + 2, 900, true));
    assertEquals(limit + 1, history.visibleDeaths(10).size());
    assertSame(local, history.get(local.id, 10));
    assertNull(history.get(new UUID(0, 1), 10));
    assertNotNull(history.get(new UUID(0, limit + 1), 10));
    history.expire(900);
    assertEquals(1, history.visibleDeaths(901).size());
    history.clear();
    for (int i = 0; i < 512; i++) history.remember(own, new byte[8], i, Long.MAX_VALUE, true);
    assertEquals(512, history.visibleDeaths(901).size());
  }

  @Test public void manualShareRestoresSceneWithoutEnablingTheCamera() throws Exception {
    var clip = recording();
    var death = new RecentDeaths.Death(UUID.randomUUID(), clip, ReplayCodec.encodePrivate(clip),
        System.currentTimeMillis(), Long.MAX_VALUE, true, true);
    death.localPov = clip.pov.encode(death.data);
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var store = new FavoriteReplays(() -> root);
    var entry = store.save(death);
    var source = store.openForSharing(entry, false, true);
    assertNull(source.pov);
    var sent = RealViewPacket.forUpload(upload(source, true, true), true, true);
    assertNull(sent.companion);
    assertEquals(5, sent.publicClip().loot.drops.size());
    assertArrayEquals(clip.origin.instance.heights, sent.publicClip().origin.instance.heights);
    assertArrayEquals(clip.origin.instance.chunks, sent.publicClip().origin.instance.chunks);
    assertEquals(1, RealViewPacket.forUpload(upload(source, true, false), true).publicClip().loot.drops.size());
  }

  @Test public void denseBattleKeepsItsFullPublicMotionAndAnOlderCopy() throws Exception {
    var source = BattleFixture.record(700);
    source.pov = RealViewPacketTest.view();
    var random = new java.util.Random(23);
    for (int i = 0; i < ReplayLoot.MAX; i++) {
      int tile = ReplayLoot.sceneTile(i % (41 * 41));
      source.loot.drops.add(new ReplayLoot.Drop(tile, 1 + i, 1 + Math.abs(random.nextLong() % 7000000000000L),
          100 + random.nextInt(3000), 11000 + random.nextInt(2500)));
    }
    source.loot.finish();
    var current = RealViewPacket.forUpload(upload(source, false, true), true, true);
    var original = RealViewPacket.forUpload(upload(source, false, false), true);
    var legacy = current.compatible();
    var full = current.publicClip();
    System.out.println("Dense public battle " + current.base.length + " bytes, previous " + original.base.length);
    assertTrue(ReplayCodec.validRelayPayload(full));
    assertTrue(current.base.length > ReplayCodec.LIMIT);
    assertEquals(ReplayLoot.MAX, full.loot.drops.size());
    assertArrayEquals(current.base, RealViewPacket.forUpload(upload(source, true, true), true, true).base);
    assertTrue(full.crowd.frames.size() >= original.publicClip().crowd.frames.size());
    assertTrue(full.crowd.shots.size() >= original.publicClip().crowd.shots.size());
    assertEquals(source.crowd.shots.size(), full.crowd.shots.size());
    assertNotNull(current.companion);
    assertTrue(RealViewPacket.join(legacy.base, legacy.companion).length <= ReplayCodec.LIMIT);
    assertTrue(ReplayCodec.validRelayPayload(legacy.publicClip()));
    assertEquals(source.deceased(), legacy.publicClip().deceased());
  }

  @Test public void oldRelaysKeepTheirExistingFormat() throws Exception {
    for (boolean late : new boolean[]{true, false}) {
      var packet = RealViewPacket.forUpload(upload(recording(), late, false), true);
      var copy = ReplayArchiveClient.decodePublic(packet);
      assertNull(copy.origin.instance);
      assertNotNull(packet.companion);
      assertEquals(1, copy.loot.drops.size());
      assertEquals(1740, copy.loot.drops.get(0).tile);
    }
  }
}
