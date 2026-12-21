package se.sandr.killcam;

import java.util.HashSet;
import java.util.Set;
import se.sandr.killcam.ReplayArena.Prop;
import se.sandr.killcam.ReplayArena.PropKey;

/** Old instance captures could use the server's next chunk instead of the rendered one.
 * Correct only simple maps corroborated by the receiving client's own scenery. */
final class ReplayInstanceAlignment {
  private ReplayInstanceAlignment() {}

  interface Scenery {
    boolean contains(PropKey key, int x, int y, int plane);
  }

  static boolean contiguous(int[] chunks) {
    if (chunks == null || chunks.length != 25 || chunks[12] < 0 || (chunks[12] & 6) != 0) return false;
    int x = chunks[12] >> 14 & 1023, y = chunks[12] >> 3 & 2047, plane = chunks[12] >> 24 & 3;
    for (int i = 0; i < chunks.length; i++) {
      int chunk = chunks[i];
      if (chunk < 0 || (chunk & 6) != 0 || (chunk >> 24 & 3) != plane
          || (chunk >> 14 & 1023) != x + i / 5 - 2 || (chunk >> 3 & 2047) != y + i % 5 - 2) return false;
    }
    return true;
  }

  // A runner can be on the other side of a boundary only close to the edge of a chunk.
  private static int shift(int tile) {
    int local = tile & 7;
    return local <= 1 ? 8 : local >= 6 ? -8 : 0;
  }

  static void align(CacheRequest.TerrainMap map, Scenery scenery) {
    int dx = shift(map.x), dy = shift(map.y);
    if ((dx == 0 && dy == 0) || map.landmarks.size() < 3) return;
    int[] center = map.tiles[ReplayGround.RADIUS * ReplayGround.GRID + ReplayGround.RADIUS];
    if (center == null) return;
    int originX = center[0] - map.x, originY = center[1] - map.y;
    int moveX = 0, moveY = 0;
    int[][] candidates = dx == 0 || dy == 0 ? new int[][] {{dx, dy}}
        : new int[][] {{dx, 0}, {0, dy}, {dx, dy}};
    Set<Integer> matched = new HashSet<>();
    boolean spreadX = false, spreadY = false;
    PropKey first = null;
    for (Prop prop : map.landmarks) {
      PropKey key = prop.key;
      if (prop.model != key.id || Math.abs(key.x - map.x) > ReplayGround.RADIUS
          || Math.abs(key.y - map.y) > ReplayGround.RADIUS) continue;
      int x = key.x + originX, y = key.y + originY;
      if (scenery.contains(key, x, y, center[2])) return; // Never override a corroborated origin.
      for (int[] candidate : candidates) {
        int sx = candidate[0], sy = candidate[1];
        if (!scenery.contains(key, x + sx, y + sy, center[2])) continue;
        if (first != null && (sx != moveX || sy != moveY)) return;
        if (first == null) first = key;
        moveX = sx;
        moveY = sy;
        matched.add(key.tile());
        spreadX |= key.x != first.x;
        spreadY |= key.y != first.y;
      }
    }
    if (matched.size() < 3 || !spreadX || !spreadY) return;
    // Keep the correction local to this prepared map and its already loaded cache region.
    for (int[] tile : map.tiles) {
      if (tile != null && (((tile[0] + moveX) >> 6) != (tile[0] >> 6)
          || ((tile[1] + moveY) >> 6) != (tile[1] >> 6))) return;
    }
    for (int[] tile : map.tiles) {
      if (tile == null) continue;
      tile[0] += moveX;
      tile[1] += moveY;
    }
  }
}
