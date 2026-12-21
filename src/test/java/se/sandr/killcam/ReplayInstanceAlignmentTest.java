package se.sandr.killcam;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
import se.sandr.killcam.ReplayArena.Prop;
import se.sandr.killcam.ReplayArena.PropKey;

public class ReplayInstanceAlignmentTest {
  private static Prop prop(int x, int y) {
    return new Prop(new PropKey(x, y, 42, 4), 42, 0, 0, 0, 0, -1, 0);
  }

  private static CacheRequest.TerrainMap instance(int x, int y) {
    ReplayClip clip = ReplayFixture.clip(243);
    int[] chunks = new int[25];
    for (int i = 0; i < 25; i++) chunks[i] = (401 + i / 5) << 14 | (401 + i % 5) << 3;
    clip.origin = new ReplayClip.Location(0, 0, x, y, chunks);
    clip.arena.frames.clear();
    clip.arena.observe(0, new ReplayArena.Snapshot(List.of(), List.of(), List.of(),
        List.of(prop(x - 9, y), prop(x - 3, y - 5), prop(x + 2, y - 5))));
    return new ReplayScene(clip).assets().maps[0];
  }

  private static int[] center(CacheRequest.TerrainMap map) {
    return map.tiles[ReplayGround.RADIUS * ReplayGround.GRID + ReplayGround.RADIUS];
  }

  @Test public void alignsOnlyWithUniqueCorroborationAndKeepsAlreadyAlignedScenes() {
    var map = instance(3223, 3220);
    int[] before = center(map).clone();
    assertEquals(3, map.landmarks.size());
    ReplayInstanceAlignment.Scenery west = (p, x, y, z) -> x == p.x + before[0] - map.x - 8
        && y == p.y + before[1] - map.y && z == 0;
    ReplayInstanceAlignment.align(map, west);
    ReplayInstanceAlignment.align(map, west);
    assertArrayEquals(new int[] {before[0] - 8, before[1], 0, 0}, center(map));
  }

  @Test public void leavesAmbiguousRepeatedSparseAndMissingLandmarksAlone() {
    var map = instance(3223, 3224);
    int[] before = center(map).clone();
    int dx = before[0] - map.x, dy = before[1] - map.y;
    ReplayInstanceAlignment.align(map, (p, x, y, z) -> x != p.x + dx || y != p.y + dy);
    assertArrayEquals(before, center(map));
    ReplayInstanceAlignment.align(map, (p, x, y, z) -> x == p.x + dx - 8 && y == p.y + dy && p.x < map.x);
    assertArrayEquals(before, center(map));
    ReplayInstanceAlignment.align(map, (p, x, y, z) -> false);
    assertArrayEquals(before, center(map));
    ReplayInstanceAlignment.align(map, (p, x, y, z) -> x == p.x + dx && y == p.y + dy);
    assertArrayEquals(before, center(map));
    var one = map.landmarks.get(0);
    map.landmarks = List.of(one, one, one);
    ReplayInstanceAlignment.align(map, (p, x, y, z) -> x == p.x + dx - 8 && y == p.y + dy);
    assertArrayEquals(before, center(map));
  }

  @Test public void guardAgainstUnknownTerrainAndAcceptAnUnambiguousNorthwardShift() {
    var map = instance(3227, 3224);
    int[] before = center(map).clone();
    ReplayInstanceAlignment.Scenery north = (p, x, y, z) -> x == p.x + before[0] - map.x
        && y == p.y + before[1] - map.y + 8;
    var old = map.tiles[0];
    map.tiles[0] = new int[] {3232, 3263, 0, 0};
    ReplayInstanceAlignment.align(map, north);
    assertArrayEquals(before, center(map));
    map.tiles[0] = old;
    ReplayInstanceAlignment.align(map, north);
    assertArrayEquals(new int[] {before[0], before[1] + 8, 0, 0}, center(map));
  }

  @Test public void ignoresRotatedDiscontinuousAndMissingTemplateChunks() {
    int[] chunks = new int[25];
    for (int i = 0; i < chunks.length; i++) chunks[i] = (400 + i / 5) << 14 | (400 + i % 5) << 3;
    assertTrue(ReplayInstanceAlignment.contiguous(chunks));
    for (int value : new int[] {chunks[0] | 2, chunks[0] | (1 << 24), chunks[1], -1}) {
      chunks[0] = value;
      assertFalse(ReplayInstanceAlignment.contiguous(chunks));
    }
    assertFalse(ReplayInstanceAlignment.contiguous(null));
  }
}
