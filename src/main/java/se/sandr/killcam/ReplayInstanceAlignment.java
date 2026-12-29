package se.sandr.killcam;

import se.sandr.killcam.ReplayArena.Prop;
import se.sandr.killcam.ReplayArena.PropKey;

final class ReplayInstanceAlignment {
  private ReplayInstanceAlignment() {}

  interface Scenery {
    boolean contains(PropKey key, int x, int y, int plane);
  }

  static boolean contiguous(int[] chunks) {
    if (chunks == null || chunks.length != 25) return false;
    int x = chunks[0] >> 14 & 1023, y = chunks[0] >> 3 & 2047, plane = chunks[0] >> 24 & 3;
    for (int i = 0; i < chunks.length; i++) {
      int chunk = chunks[i];
      if (chunk < 0 || (chunk & 6) != 0 || (chunk >> 24 & 3) != plane
          || (chunk >> 14 & 1023) != x + i / 5 || (chunk >> 3 & 2047) != y + i % 5) return false;
    }
    return true;
  }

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
    PropKey first = null, second = null;
    boolean confirmed = false;
    for (Prop prop : map.landmarks) {
      PropKey key = prop.key;
      if (prop.model != key.id || Math.abs(key.x - map.x) > ReplayGround.RADIUS
          || Math.abs(key.y - map.y) > ReplayGround.RADIUS) continue;
      int x = key.x + originX, y = key.y + originY;
      if (scenery.contains(key, x, y, center[2])) return;
      // Try each axis and their combination. A single possible axis needs only the last check.
      for (int axis = dx == 0 || dy == 0 ? 2 : 0; axis <= 2; axis++) {
        int sx = axis == 1 ? 0 : dx, sy = axis == 0 ? 0 : dy;
        if (!scenery.contains(key, x + sx, y + sy, center[2])) continue;
        if (first != null && (sx != moveX || sy != moveY)) return;
        if (first == null) {
          first = key;
          moveX = sx;
          moveY = sy;
        } else if (key.tile() != first.tile()) {
          if (second == null) second = key;
          else if (key.tile() != second.tile() && (key.x != first.x || key.x != second.x)
              && (key.y != first.y || key.y != second.y)) confirmed = true;
        }
      }
    }
    if (!confirmed) return;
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
