package se.sandr.killcam;

import java.util.BitSet;
import net.runelite.api.WorldView;

final class ReplayInstance {
  static final int WIDTH = width(ReplayGround.RADIUS), COUNT = WIDTH * WIDTH;
  static final int SIDE = WIDTH * 8, GRID = SIDE + 1;
  static final short UNKNOWN = Short.MIN_VALUE;
  final int x, y, plane, radius, width, side, grid;
  final int[][] chunks;
  final short[][] heights;
  final BitSet bridges;
  final int[] legacy;
  private final int legacyStart;
  private final BitSet clipped = new BitSet();

  ReplayInstance(int centerX, int centerY, int plane, BitSet bridges) {
    this(centerX, centerY, plane, bridges, ReplayGround.RADIUS);
  }

  ReplayInstance(int centerX, int centerY, int plane, BitSet bridges, int radius) {
    this(centerX, centerY, plane, bridges, radius, false);
  }

  ReplayInstance(int centerX, int centerY, int plane, BitSet bridges, int radius, boolean ordinary) {
    this.radius = radius;
    width = width(radius);
    side = width * 8;
    grid = side + 1;
    x = start(centerX, radius);
    y = start(centerY, radius);
    legacyStart = legacyStart(centerX, centerY, x, y, width);
    this.plane = plane;
    this.bridges = bridges;
    legacy = ordinary ? null : new int[25];
    chunks = ordinary ? new int[4][] : new int[4][width * width];
    heights = new short[4][];
  }

  private static int width(int radius) {
    return (2 * radius + 1 + 7 + 7) / 8;
  }

  private static int start(int tile, int radius) {
    return (tile - radius) & ~7;
  }

  private static int legacyStart(int x, int y, int startX, int startY, int width) {
    return ((x - startX) / 8 - 2) * width + (y - startY) / 8 - 2;
  }

  boolean ordinary() { return legacy == null; }

  void copyLegacy() {
    if (ordinary()) return;
    for (int i = 0; i < 5; i++)
      System.arraycopy(chunks[plane], legacyStart + i * width, legacy, i * 5, 5);
  }

  int chunkAt(int worldX, int worldY) {
    int i = (worldX - x) >> 3, j = (worldY - y) >> 3;
    return i < 0 || j < 0 || i >= width || j >= width ? -1 : i * width + j;
  }

  static ReplayInstance capture(WorldView view, int plane, int x, int y, ReplayInstance last) {
    if (view == null || plane < 0 || plane > 3) return null;
    boolean ordinary = !view.isInstance();
    int[][][] source = ordinary ? null : view.getInstanceTemplateChunks();
    int[][][] levels = view.getTileHeights();
    byte[][][] flags = plane == 3 ? null : view.getTileSettings();
    if (ordinary && levels == null && flags == null) return null;
    int sx = start(x, ReplayGround.RADIUS), sy = start(y, ReplayGround.RADIUS);
    int bx = sx - view.getBaseX(), by = sy - view.getBaseY();
    if (last != null && (last.plane != plane || last.radius != ReplayGround.RADIUS || last.x != sx || last.y != sy
        || last.ordinary() != ordinary || !ordinary && last.legacyStart != legacyStart(x, y, sx, sy, WIDTH))) last = null;
    BitSet prior = last == null ? null : last.bridges;
    BitSet bridges = bridges(flags, source, plane, bx, by, prior, ordinary);
    if (last != null && prior == bridges && last.read(source, levels, bx, by, true)) return last;
    ReplayInstance result = new ReplayInstance(x, y, plane, bridges, ReplayGround.RADIUS, ordinary);
    result.read(source, levels, bx, by, false);
    result.copyLegacy();
    return result;
  }

  private boolean read(int[][][] source, int[][][] levels, int bx, int by, boolean compare) {
    for (int z = 0; z < chunks.length; z++) {
      int[] layer = chunks[z];
      for (int i = 0; layer != null && i < COUNT; i++) {
        int u = (bx >> 3) + i / WIDTH, v = (by >> 3) + i % WIDTH;
        int value = chunk(source, z, u, v);
        boolean outside = value < 0 && outsideScene(source, z, u, v);
        if (compare) {
          if (layer[i] != value || clipped.get(z * COUNT + i) != outside) return false;
        } else {
          layer[i] = value;
          if (outside) clipped.set(z * COUNT + i);
        }
      }
      int[][] level = levels != null && z < levels.length ? levels[z] : null;
      if (compare && (level == null) != (heights[z] == null)) return false;
      if (level == null) continue;
      if (!compare) heights[z] = new short[GRID * GRID];
      short[] copy = heights[z];
      for (int i = 0; i < GRID; i++) {
        int u = bx + i;
        int[] row = u < 0 || u >= level.length ? null : level[u];
        for (int j = 0; j < GRID; j++) {
          int v = by + j;
          int h = row != null && v >= 0 && v < row.length ? row[v] : UNKNOWN;
          short value = h > -32768 && h < 32768 ? (short) -h : UNKNOWN;
          if (!compare) copy[i * GRID + j] = value;
          else if (copy[i * GRID + j] != value) return false;
        }
      }
    }
    return true;
  }

  private static boolean outsideScene(int[][][] source, int z, int x, int y) {
    if (source == null || z >= source.length || source[z] == null) return false;
    int[][] level = source[z];
    return x < 0 || y < 0 || x >= level.length || level[x] != null && y >= level[x].length;
  }

  private static int chunk(int[][][] source, int z, int x, int y) {
    if (source == null || z >= source.length || source[z] == null || x < 0 || x >= source[z].length)
      return -1;
    int[] row = source[z][x];
    if (row == null || y < 0 || y >= row.length) return -1;
    int value = row[y];
    return value >>> 26 == 0 ? value : -1;
  }

  static boolean sameWindow(int x, int y, int[] from, ReplayInstance first,
      int nextX, int nextY, int[] to, ReplayInstance second) {
    if (from == null || to == null) return from == to;
    int dx = (nextX >> 3) - (x >> 3), dy = (nextY >> 3) - (y >> 3);
    if (from.length != 25 || to.length != 25 || Math.abs(dx) > 2 || Math.abs(dy) > 2) return false;
    if (first != null && second != null)
      return first.hasSurface(x, y) && second.hasSurface(nextX, nextY) && first.sameLayout(second);
    if (from[12] >>> 26 != 0 || to[12] >>> 26 != 0) return false;
    for (int i = 0; i < 25; i++) {
      int u = i / 5 - dx, v = i % 5 - dy;
      if (u < 0 || u >= 5 || v < 0 || v >= 5) continue;
      if (from[i] != to[u * 5 + v] || from[i] != -1 && from[i] >>> 26 != 0) return false;
    }
    return true;
  }

  private boolean hasSurface(int worldX, int worldY) {
    if (ordinary()) return true;
    int i = chunkAt(worldX, worldY);
    return i >= 0 && (chunks[plane][i] >= 0 || bridge(worldX, worldY)
        && chunks.length > plane + 1 && chunks[plane + 1][i] >= 0);
  }

  boolean sameLayout(ReplayInstance other) {
    if (this == other) return true;
    if (plane != other.plane) return false;
    if (ordinary() || other.ordinary()) return ordinary() == other.ordinary();
    for (int i = 0; i < width * width; i++) {
      int wx = x + i / width * 8, wy = y + i % width * 8;
      int j = other.chunkAt(wx, wy);
      if (j < 0) continue;
      for (int z = 0; z <= plane; z++) {
        if (clipped.get(z * COUNT + i) || other.clipped.get(z * COUNT + j)) continue;
        if (chunks[z][i] != other.chunks[z][j]
            || chunks[z][i] >= 0 && !sameHeights(i, other, j, z)) return false;
      }
      if (clipped.get((plane + 1) * COUNT + i) || other.clipped.get((plane + 1) * COUNT + j)) continue;
      int deck = hasBridge(i) ? chunks[plane + 1][i] : -1;
      int next = other.hasBridge(j) ? other.chunks[plane + 1][j] : -1;
      if (deck != next || deck >= 0 && !sameHeights(i, other, j, plane + 1)) return false;
      if (deck >= 0)
        for (int a = wx; a < wx + 8; a++) for (int b = wy; b < wy + 8; b++)
          if (bridge(a, b) != other.bridge(a, b)) return false;
    }
    return true;
  }

  private boolean sameHeights(int i, ReplayInstance other, int j, int z) {
    short[] a = heights[z], b = other.heights[z];
    if (a == null || b == null) return true;
    int u = (i / width * grid + i % width) * 8, v = (j / other.width * other.grid + j % other.width) * 8;
    for (int dx = 0; dx <= 8; dx++, u += grid, v += other.grid) for (int dy = 0; dy <= 8; dy++) {
      short h = a[u + dy], k = b[v + dy];
      if (h == UNKNOWN || k == UNKNOWN || h == k) continue;
      if (z <= plane) return false;
      int wx = x + i / width * 8 + dx, wy = y + i % width * 8 + dy;
      if (bridge(wx, wy) || bridge(wx - 1, wy) || bridge(wx, wy - 1) || bridge(wx - 1, wy - 1)) return false;
    }
    return true;
  }

  private static BitSet bridges(byte[][][] settings, int[][][] source, int plane,
      int bx, int by, BitSet prior, boolean ordinary) {
    if (settings == null || settings.length < 2 || settings[1] == null) return null;
    BitSet result = prior == null ? new BitSet() : prior;
    for (int i = 0; i < SIDE; i++) {
      int x = bx + i;
      byte[] row = x < 0 || x >= settings[1].length ? null : settings[1][x];
      for (int j = 0; j < SIDE; j++) {
        int y = by + j, bit = i * SIDE + j;
        boolean marked = row != null && y >= 0 && y < row.length && (row[y] & 2) != 0
            && (ordinary || chunk(source, plane + 1, x >> 3, y >> 3) >= 0);
        if (marked == result.get(bit)) continue;
        if (result == prior) {
          result = new BitSet(SIDE * SIDE);
          result.or(prior);
        }
        result.set(bit, marked);
      }
    }
    return result;
  }

  boolean hasBridge(int index) {
    if (bridges == null || bridges.isEmpty()) return false;
    int start = index / width * 8 * side + index % width * 8;
    for (int i = 0; i < 8; i++, start += side) {
      int bit = bridges.nextSetBit(start);
      if (bit < 0) return false;
      if (bit < start + 8) return true;
    }
    return false;
  }

  boolean bridge(int worldX, int worldY) {
    int i = worldX - x, j = worldY - y;
    return bridges != null && i >= 0 && i < side && j >= 0 && j < side && bridges.get(i * side + j);
  }

  int height(int z, int worldX, int worldY, int fallback) {
    int i = worldX - x, j = worldY - y;
    if (z >= heights.length || heights[z] == null || i < 0 || i >= grid || j < 0 || j >= grid)
      return fallback;
    short h = heights[z][i * grid + j];
    return h == UNKNOWN ? fallback : h;
  }
}
