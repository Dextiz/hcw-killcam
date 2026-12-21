package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.UUID;
import net.runelite.api.Client;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.gameval.InventoryID;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReplayItemsTest {
  @Rule public TemporaryFolder folder = new TemporaryFolder();

  private static ItemContainer container(Item[] items) {
    return (ItemContainer) Proxy.newProxyInstance(ItemContainer.class.getClassLoader(),
        new Class<?>[]{ItemContainer.class}, (proxy, method, args) -> {
          switch (method.getName()) {
            case "size": return items.length;
            case "getItem": return items[(int) args[0]];
            default: throw new AssertionError(method);
          }
        });
  }

  private static ReplayItems capture(Item[] pack, Item[] worn) {
    Client client = (Client) Proxy.newProxyInstance(Client.class.getClassLoader(),
        new Class<?>[]{Client.class}, (proxy, method, args) -> {
          if (!method.getName().equals("getItemContainer")) throw new AssertionError(method);
          switch ((int) args[0]) {
            case InventoryID.INV: return pack == null ? null : container(pack);
            case InventoryID.WORN: return worn == null ? null : container(worn);
            default: throw new AssertionError("Unexpected container");
          }
        });
    return KillCamRuntime.captureItems(client);
  }

  static ReplayClip recorded() {
    var recorder = new ReplayRecorder();
    Item[] pack = new Item[28], worn = new Item[14];
    pack[0] = new Item(385, 1);
    pack[2] = new Item(-1, 0);
    pack[27] = new Item(995, Integer.MAX_VALUE);
    worn[3] = new Item(4151, 1);
    worn[6] = new Item(999, 1);
    worn[12] = new Item(2550, 1);
    worn[13] = new Item(892, 977);
    int end = ReplayFixture.DEATH + ReplayClip.AFTER;
    for (int time = 0; time <= end; time += 100) {
      var sample = ReplayFixture.sample(time, 243);
      sample.rich = true;
      if (time == ReplayFixture.DEATH) sample.items = capture(pack, worn);
      if (time > ReplayFixture.DEATH) {
        Arrays.fill(pack, null);
        Arrays.fill(worn, null);
      }
      recorder.sample(time, sample);
    }
    recorder.confirm(end, ReplayFixture.DEATH);
    return recorder.finish(end);
  }

  private static byte[] movingFight(int step) throws IOException {
    var recorder = new ReplayRecorder();
    int end = ReplayFixture.DEATH + ReplayClip.AFTER;
    for (int time = 0; time <= end; time += 20) {
      var sample = ReplayFixture.sample(time, 243);
      if (time % (time <= ReplayFixture.DEATH ? step : 40) != 0
          && sample.state.hit == null && sample.state.shot == null) continue;
      sample.rich = true;
      if (sample.death) sample.items = recorded().items;
      int cycle = Math.min(time, ReplayFixture.DEATH) / 20;
      var player = sample.state.actor;
      player.yaw = (cycle * 16) & 2047;
      player.motion = new KillCamRuntime.MotionData(4 * (cycle % 32), 64, 819, cycle % 6, true);
      var npc = sample.state.npc.actor;
      npc.yaw = (cycle * 8) & 2047;
      npc.motion = new KillCamRuntime.MotionData(32, 2 * (cycle % 64), -1, 0, true);
      recorder.sample(time, sample);
    }
    recorder.confirm(end, ReplayFixture.DEATH);
    return ReplayCodec.encodeForRelay(recorder.finish(end), true, ReplayCodec.LIMIT, true);
  }

  @Test public void combatSubtilePositionsAndItemsArriveTogether() throws Exception {
    byte[] before = movingFight(40), now = movingFight(20);
    var baseline = ReplayCodec.decode(before);
    var clip = ReplayCodec.decode(now);
    // Both cadences already record the off-cycle hitsplat at 1500 ms (900 ms into the clip).
    assertNotNull(baseline.frames.get(baseline.frameAt(900)).state.hit);
    assertEquals(ReplayClip.BEFORE / 40 - 1, clip.frames.size() - baseline.frames.size());
    for (int t = 0; t <= ReplayClip.BEFORE; t += 20) {
      var frame = clip.frames.get(clip.frameAt(t));
      assertEquals(t, frame.time);
      int cycle = (t + ReplayFixture.DEATH - ReplayClip.BEFORE) / 20;
      assertEquals(4 * (cycle % 32), frame.state.actor.motion.x);
      assertEquals((cycle * 8) & 2047, frame.state.npc.actor.yaw);
    }
    assertEquals(977, clip.items.equipment[3].quantity);
    assertEquals(385, clip.items.inventory[0].id);
    assertEquals(54, clip.frames.get(clip.frameAt(9_400)).state.shot.id);
    assertTrue(ReplayCodec.validRelayPayload(clip));
    assertTrue(now.length <= ReplayCodec.LIMIT);
    assertEquals(clip.frames.size(), ReplayCodec.decode(ReplayCodec.withoutItems(now)).frames.size());
    System.out.printf("Motion test: %d frames / %d bytes -> %d frames / %d bytes%n",
        baseline.frames.size(), before.length, clip.frames.size(), now.length);
  }

  @Test public void capturesOnlyOwnedSlotsAtDeathAndRestoresThemAfterRestart() throws Exception {
    ReplayClip clip = recorded();
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var entry = new FavoriteReplays(() -> root).save(new RecentDeaths.Death(UUID.randomUUID(), clip,
        ReplayCodec.encode(clip), 123456L, 0, true, true));
    var saved = new FavoriteReplays(() -> root).openForSharing(entry);
    var snapshot = saved.items;
    assertEquals(28, snapshot.inventory.length);
    assertEquals(385, snapshot.inventory[0].id);
    assertNull(snapshot.inventory[2]);
    assertEquals(Integer.MAX_VALUE, snapshot.inventory[27].quantity);
    assertEquals(11, snapshot.equipment.length);
    assertEquals(977, snapshot.equipment[3].quantity);
    assertEquals(4151, snapshot.equipment[4].id);
    assertEquals(2550, snapshot.equipment[10].id);
    assertEquals(3, Arrays.stream(snapshot.equipment).filter(java.util.Objects::nonNull).count());
  }

  @Test public void compatibleViewersGetTheSameEventsAndNoInventedItems() throws Exception {
    var clip = recorded();
    var rich = ReplayCodec.encodeForRelay(clip, true, ReplayCodec.LIMIT, true);
    assertEquals(16, rich[0]);
    assertEquals(977, ReplayCodec.decode(rich).items.equipment[3].quantity);
    var original = ReplayCodec.withoutItems(rich);
    assertEquals(79, original[0]);
    assertEquals(15, ReplayCodec.previousTrack(original)[0]);
    assertArrayEquals(original, ReplayCodec.encodeForRelay(clip, true, original.length, true));
    var old = ReplayCodec.decode(original);
    assertNull(old.items);
    var gear = ReplayItemPanel.visibleGear(old);
    assertEquals(4587, gear[4].id);
    assertNull(gear[3]);
    assertNull(gear[10]);
    assertNull(ReplayCodec.decode(ReplayCodec.legacyCopy(ReplayCodec.decode(rich), ReplayCodec.LIMIT)).items);
    assertNull(capture(null, null));
    clip.items = capture(new Item[0], null);
    var empty = ReplayCodec.decode(ReplayCodec.encode(clip)).items;
    assertNotNull(empty.inventory);
    assertNull(empty.equipment);
  }

  @Test public void rejectsTruncatedNestedOrOutOfRangeItemData() throws Exception {
    var clip = recorded();
    byte[] wire = ReplayCodec.encode(clip);
    int events = ByteBuffer.wrap(wire).getShort(1) + 3;
    for (int length = 1; length <= events + 1; length++) {
      byte[] bad = Arrays.copyOf(wire, length);
      assertThrows(IOException.class, () -> ReplayCodec.decode(bad));
    }
    wire[events] = 16;
    assertThrows(IOException.class, () -> ReplayCodec.decode(wire));
    clip.items.inventory[0] = new ReplayItems.Stack(1, 0);
    assertThrows(IOException.class, () -> ReplayCodec.encode(clip));
    clip.items.inventory[0] = new ReplayItems.Stack(65535, 1);
    assertThrows(IOException.class, () -> ReplayCodec.encode(clip));
  }

  @Test public void pkSnapshotBelongsToTheRecorderAndDoesNotIncludeTheBank() throws Exception {
    var clip = ReplayFixture.pkClip(243);
    clip.localMotion = clip.rich = true;
    clip.items = recorded().items;
    var shared = ReplayCodec.decode(ReplayCodec.encodeForRelay(clip, true, ReplayCodec.LIMIT, true));
    assertTrue(ReplayCodec.validRelayPayload(shared));
    assertEquals(clip.name, shared.name);
    assertEquals(clip.pkVictim, shared.pkVictim);
    assertEquals(4151, shared.items.equipment[4].id);
    assertNull(shared.bank);
  }
}
