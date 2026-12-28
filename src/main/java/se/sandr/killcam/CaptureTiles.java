package se.sandr.killcam;

import java.util.BitSet;
import net.runelite.api.Tile;
import net.runelite.api.WorldView;

final class CaptureTiles {
  interface Visitor { void visit(int x, int y, Tile tile); }

  static Tile[][] level(WorldView view, int plane) {
    if (view == null || view.getScene() == null) return null;
    Tile[][][] tiles = view.getScene().getTiles();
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
