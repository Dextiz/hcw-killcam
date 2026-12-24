package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.List;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.ObjectID;
import org.junit.Test;

/** The shared field schema enforces both writer and reader boundaries, not only decoder limits. */
public class ReplayWireSchemaTest {
  private static ReplayClip arena(ReplayArena.Snapshot snapshot) {
    ReplayClip clip = ReplayFixture.clip(243);
    clip.rich = clip.localMotion = true;
    clip.arena.observe(0, snapshot);
    return clip;
  }

  @Test public void invalidArenaRowsRejectBeforeAReplayCanBeUploaded() {
    var badFloor = new ReplayArena.Floor(3222, 3218, ObjectID.PRIF_GAUNTLET_FLOOR_TILE_01_WARNING, 32, 512);
    var badId = new ReplayArena.Floor(3222, 3218, 200, 10, 512);
    var badTornado = new ReplayArena.Tornado(7, NpcID.CRYSTAL_HUNLLEF_CRYSTALS, 3223 * 128, 3218 * 128, 2048, -1, 0);
    var badImpact = new ReplayArena.Impact(156, 3225 * 128, 3220 * 128, -4097, 2);
    var key = new ReplayArena.PropKey(3221, 3218, 200, 10);
    var badHeight = new ReplayArena.Prop(key, 201, 3221 * 128, 3218 * 128, 16384, 0, 819, 3);
    var badAbsent = new ReplayArena.Prop(key, -1, -1, 0, 0, 0, -1, 0);
    List<ReplayArena.Snapshot> invalid = List.of(
        new ReplayArena.Snapshot(List.of(badFloor), List.of(), List.of()),
        new ReplayArena.Snapshot(List.of(badId), List.of(), List.of()),
        new ReplayArena.Snapshot(List.of(), List.of(badTornado), List.of()),
        new ReplayArena.Snapshot(List.of(), List.of(), List.of(badImpact)),
        new ReplayArena.Snapshot(List.of(), List.of(), List.of(), List.of(badHeight)),
        new ReplayArena.Snapshot(List.of(), List.of(), List.of(), List.of(badAbsent)));
    for (var snapshot : invalid) assertThrows(IOException.class, () -> ReplayCodec.encodePrivate(arena(snapshot)));
  }

  @Test public void validArenaBoundaryValuesKeepTheirExactLegacyShape() throws Exception {
    var floor = new ReplayArena.Floor(3222, 3218, ObjectID.PRIF_GAUNTLET_FLOOR_TILE_01_WARNING, 31, 2047);
    var tornado = new ReplayArena.Tornado(65535, NpcID.CRYSTAL_HUNLLEF_CRYSTALS, 3223 * 128, 3218 * 128, 2047, 65535, 65535);
    var impact = new ReplayArena.Impact(65535, 3225 * 128, 3220 * 128, -4096, 65535);
    var key = new ReplayArena.PropKey(3221, 3218, (1 << 24) - 1, 31);
    var prop = new ReplayArena.Prop(key, (1 << 24) - 1, 3221 * 128, 3218 * 128, 16383, 2047, 65535, 65535);
    var snapshot = new ReplayArena.Snapshot(List.of(floor), List.of(tornado), List.of(impact), List.of(prop));
    ReplayClip clip = arena(snapshot);
    var copy = ReplayCodec.decode(ReplayCodec.encodePrivate(clip));
    assertEquals(snapshot, copy.arena.frames.get(0).snapshot);
  }

  @Test public void invalidSharedFieldsAndUnorderedTimelinesReject() {
    ReplayClip badPlane = ReplayFixture.clip(243);
    var origin = badPlane.origin;
    badPlane.origin = new ReplayClip.Location(origin.time, 4, origin.x, origin.y, origin.chunks);
    assertThrows(IOException.class, () -> ReplayCodec.encode(badPlane));

    ReplayClip badOutfit = ReplayFixture.clip(243);
    badOutfit.looks.get(0).dyes = new short[1][];
    assertThrows(IOException.class, () -> ReplayCodec.encode(badOutfit));

    ReplayClip badName = ReplayFixture.clip(243);
    badName.name = "x".repeat(161);
    assertThrows(IOException.class, () -> ReplayCodec.encode(badName));

    ReplayClip badTime = ReplayFixture.clip(243);
    var first = badTime.frames.get(0);
    badTime.frames.add(new ReplayClip.Frame(1, first.look, first.state));
    assertThrows(IOException.class, () -> ReplayCodec.encode(badTime));
  }
}
