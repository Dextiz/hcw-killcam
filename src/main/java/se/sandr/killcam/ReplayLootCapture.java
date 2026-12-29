package se.sandr.killcam;

import static se.sandr.killcam.ReplayLoot.MAX;
import java.util.*;
import net.runelite.api.Tile;
import net.runelite.api.TileItem;
import net.runelite.api.WorldView;
import se.sandr.killcam.ReplayLoot.Stack;
import static java.lang.Math.*;

final class ReplayLootCapture extends CaptureTiles {
  private final Map<Integer, Stack[]> piles = new HashMap<>();
  private List<Stack> snapshot = List.of();
  private int count, focusX, focusY;
  private boolean overflow, updated;

  @Override void clearTiles() {
    super.clearTiles();
    count = 0;
    overflow = false;
    piles.clear();
    snapshot = List.of();
  }

  void changed(Tile tile) {
    if (scene == null || tile == null) return;
    var p = tile.getSceneLocation();
    if (p != null) mark(p.getX(), p.getY(), 256);
  }

  List<Stack> sample(WorldView view, int level, int playerX, int playerY) {
    boolean initial = enter(view, level);
    if (!initial && !dirty() && (!overflow || playerX == focusX && playerY == focusY)) return snapshot;
    Tile[][] tiles = level(view, level);
    if (tiles == null) {
      reset();
      return snapshot;
    }
    updated = false;
    if (!overflow) {
      visit(tiles, 0, 0, 255, 255, 256, initial ? null : changedTiles, (x, y, tile) -> {
        if (!overflow && (!initial || tile != null && tile.getItemLayer() != null)) updated |= read(x, y, tile);
      });
    }
    if (overflow) {
      focusX = playerX;
      focusY = playerY;
      prioritize(tiles);
      updated = true;
    }
    changedTiles.clear();
    if (updated) {
      var items = new ArrayList<Stack>(count);
      for (var pile : piles.values()) Collections.addAll(items, pile);
      snapshot = Collections.unmodifiableList(items);
    }
    return snapshot;
  }

  // Visit complete boundary columns and the two ends of each interior column.
  private void prioritize(Tile[][] tiles) {
    piles.clear();
    count = 0;
    overflow = false;
    int x = focusX - baseX, y = focusY - baseY, distance = max(abs(x), abs(y));
    for (int ring = max(0, distance - 255); ring <= distance + 255 && !overflow; ring++) {
      for (int col = max(0, x - ring); col <= x + ring && col < 256 && col < tiles.length && !overflow; col++) {
        Tile[] column = tiles[col];
        if (column == null) continue;
        int stride = abs(col - x) == ring ? 1 : ring * 2;
        int low = stride == 1 ? max(0, y - ring) : y - ring;
        for (int row = low; row <= y + ring && row < 256 && row < column.length && !overflow; row += stride) {
          if (row < 0) continue;
          Tile tile = column[row];
          if (tile != null && (tile.getItemLayer() != null || changedTiles.get(col << 8 | row))) read(col, row, tile);
        }
      }
    }
  }

  private boolean read(int x, int y, Tile tile) {
    int key = x << 8 | y;
    var old = piles.remove(key);
    if (old != null) count -= old.length;
    List<TileItem> items = tile == null ? null : tile.getGroundItems();
    if (items == null || items.isEmpty()) return old != null;
    var totals = new LinkedHashMap<Integer, Long>(min(16, items.size()));
    int seen = 0;
    for (TileItem item : items) {
      if (++seen > MAX) break;
      int id = item.getId(), amount = item.getQuantity();
      if (id >= 0 && id <= ReplayItems.MAX_ID && amount > 0) totals.merge(id, (long) amount, Long::sum);
    }
    int length = min(totals.size(), MAX - count);
    overflow |= length < totals.size();
    if (length == 0) return old != null;
    var pile = new Stack[length];
    int index = 0;
    for (var entry : totals.entrySet()) {
      if (index >= length) break;
      pile[index++] = new Stack(baseX + x, baseY + y, entry.getKey(), entry.getValue());
    }
    count += length;
    piles.put(key, pile);
    return true;
  }
}
