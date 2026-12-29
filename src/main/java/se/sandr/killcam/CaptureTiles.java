package se.sandr.killcam;

import java.util.BitSet;
import net.runelite.api.Tile;
import net.runelite.api.Scene;
import net.runelite.api.WorldView;

abstract class CaptureTiles {
  final BitSet changedTiles = new BitSet();
  Scene scene;
  int baseX, baseY;
  private int plane;

  void reset() { clearTiles(); }

  void clearTiles() {
    scene = null;
    changedTiles.clear();
  }

  final boolean enter(WorldView view, int level) {
    Scene current = view == null ? null : view.getScene();
    if (current == null) {
      clearTiles();
      return false;
    }
    int x = view.getBaseX(), y = view.getBaseY();
    if (scene == current && plane == level && baseX == x && baseY == y) return false;
    clearTiles();
    scene = current;
    plane = level;
    baseX = x;
    baseY = y;
    return true;
  }

  final boolean dirty() { return !changedTiles.isEmpty(); }

  final void mark(int x, int y, int width) {
    if (x >= 0 && x < width && y >= 0 && y < width) changedTiles.set(x * width + y);
  }

  interface Visitor { void visit(int x, int y, Tile tile); }

  static Tile[][] level(WorldView view, int plane) {
    var scene = view == null ? null : view.getScene();
    var tiles = scene == null ? null : scene.getTiles();
    return tiles == null || plane < 0 || plane >= tiles.length ? null : tiles[plane];
  }

  static void visit(Tile[][] tiles, int minX, int minY, int maxX, int maxY,
      int width, BitSet dirty, Visitor visitor) {
    if (tiles == null) return;
    if (dirty != null) {
      for (int bit = dirty.nextSetBit(0); bit >= 0; bit = dirty.nextSetBit(bit + 1)) {
        int x = minX + bit / width, y = minY + bit % width;
        if (x >= 0 && x < tiles.length && tiles[x] != null && y >= 0 && y < tiles[x].length)
          visitor.visit(x, y, tiles[x][y]);
      }
    } else {
      for (int x = Math.max(0, minX); x < tiles.length && x <= maxX; x++) {
        if (tiles[x] == null) continue;
        for (int y = Math.max(0, minY); y < tiles[x].length && y <= maxY; y++)
          visitor.visit(x, y, tiles[x][y]);
      }
    }
  }
}
