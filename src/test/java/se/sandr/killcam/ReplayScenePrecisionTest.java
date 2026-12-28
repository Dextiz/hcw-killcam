package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplaySceneTransferTest.*;

import java.util.Random;
import java.util.UUID;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReplayScenePrecisionTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();

  private static ReplayClip recording(boolean compact) {
    var clip = BattleFixture.record(compact ? 140 : 700);
    clip.pov = RealViewPacketTest.view();
    var random = new Random(399);
    for (int i = 0; i < ReplayLoot.MAX; i++) {
      int tile = ReplayLoot.sceneTile(i % (41 * 41));
      clip.loot.drops.add(new ReplayLoot.Drop(tile, i + 1, 1 + Math.abs(random.nextLong() % 7000000000000L),
          100 + random.nextInt(3000), 11000 + random.nextInt(2500)));
    }
    clip.loot.finish();
    if (compact) for (var frame : clip.crowd.frames) for (var member : frame.members) {
      var actor = member.actor;
      actor.x = clip.origin.x + member.key % 10;
      actor.y = clip.origin.y + member.key / 10;
      actor.seq = 819;
      actor.frame = actor.yaw = 0;
    }
    return clip;
  }

  private static int motion(ReplayClip clip) {
    int count = 0;
    for (var frame : clip.crowd.frames)
      for (var member : frame.members) if (member.actor.motion != null) count++;
    return count;
  }

  private static void check(ReplayClip source, boolean compact, boolean late) throws Exception {
    var sender = ReplayUpload.prepare(source, 1, 2, late ? null : caps(true));
    sender.begin(0);
    assertEquals(ReplayUpload.Action.SEND, sender.next(caps(true), 1));
    var packet = RealViewPacket.forUpload(payload(sender), true, true);
    var complete = packet.publicClip();
    var compatible = packet.compatible();
    var legacy = compatible.publicClip();
    var direct = upload(source, late, false);
    var before = RealViewPacket.forUpload(direct, true).publicClip();
    int inner = ReplayCodec.decode(packet.base).loot.drops.size();
    System.out.printf("compact=%b late=%b base=%d motion=%d/%d inner=%d full=%d legacy=%d direct=%d%n",
        compact, late, packet.base.length, motion(complete), motion(source), inner,
        complete.loot.drops.size(), legacy.loot.drops.size(), before.loot.drops.size());
    assertEquals(compact, packet.base.length <= ReplayCodec.LIMIT);
    assertTrue(ReplayCodec.validRelayPayload(complete));
    assertTrue(ReplayCodec.validRelayPayload(legacy));
    assertTrue(complete.loot.includes(source.loot));
    assertEquals(source.loot.drops.size(), complete.loot.drops.size());
    assertNotNull(packet.companion);
    assertTrue(RealViewPacket.join(compatible.base, compatible.companion).length <= ReplayCodec.LIMIT);
    assertEquals(before.loot.drops.size(), legacy.loot.drops.size());
    assertTrue(legacy.loot.includes(before.loot));
    assertEquals(ReplayUpload.Action.SEND, sender.response(413));
    assertArrayEquals(direct, payload(sender));
    assertEquals(motion(source), motion(complete));
    assertTrue(inner < source.loot.drops.size());
    if (compact) assertTrue(inner < legacy.loot.drops.size());
    assertEquals(source.crowd.frames.size(), complete.crowd.frames.size());
    for (int i = 0; i < source.crowd.frames.size(); i++) {
      var first = source.crowd.frames.get(i);
      var second = complete.crowd.frames.get(i);
      assertEquals(first.time, second.time);
      assertEquals(first.members.length, second.members.length);
      for (int j = 0; j < first.members.length; j++) {
        var a = first.members[j].actor.motion;
        var b = second.members[j].actor.motion;
        if (a == null) assertNull(b);
        else {
          assertNotNull(b);
          assertEquals(a.x, b.x);
          assertEquals(a.y, b.y);
          assertEquals(a.action, b.action);
        }
      }
    }
  }

  @Test public void wideBattleKeepsMotionAndRestoresLegacyPiles() throws Exception {
    check(recording(false), false, false);
  }

  @Test public void compactBaseStillRepacksPilesForOlderReaders() throws Exception {
    check(recording(true), true, false);
  }

  @Test public void cacheReplacesARepackedTrackOnlyWithItsMatchingCompleteScene() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    long now = System.currentTimeMillis();
    var cache = new DownloadedReplays(() -> root, () -> now);
    for (boolean compact : new boolean[]{true, false}) {
      var source = recording(compact);
      var current = RealViewPacket.received(upload(source, false, true));
      var previous = current.compatible();
      assertFalse(java.util.Arrays.equals(previous.base, current.base));
      UUID id = new UUID(0, compact ? 91 : 92);
      var old = previous.entry(id, previous.publicClip(), now, Long.MAX_VALUE, true);
      assertNotNull(cache.save(old));
      var unrelated = RealViewPacket.received(upload(recording(!compact), false, true));
      assertNull(cache.save(unrelated.entry(id, unrelated.publicClip(), now, Long.MAX_VALUE, true)));
      var full = current.entry(id, current.publicClip(), now, Long.MAX_VALUE, true);
      var upgraded = cache.save(full);
      assertNotNull(upgraded);
      var opened = new DownloadedReplays(() -> root, () -> now).open(upgraded);
      assertArrayEquals(current.base, opened.data);
      assertArrayEquals(current.scene, opened.playbackScene());
      assertArrayEquals(current.companion, opened.playbackPov());
      assertNull(cache.save(old));
    }
  }

  @Test public void savedBattleKeepsEverySurvivingOffsetAfterLateHandshake() throws Exception {
    var source = recording(false);
    var death = new RecentDeaths.Death(UUID.randomUUID(), source, ReplayCodec.encodePrivate(source),
        System.currentTimeMillis(), Long.MAX_VALUE, true, true);
    death.localPov = source.pov.encode(death.data);
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var store = new FavoriteReplays(() -> root);
    var entry = store.save(death);
    var local = store.open(entry);
    var shared = store.openForSharing(entry, true, true);
    assertEquals(motion(source), motion(local));
    assertEquals(motion(source), motion(shared));
    assertTrue(local.loot.includes(source.loot));
    assertTrue(shared.loot.includes(source.loot));
    check(shared, false, true);
  }
}
