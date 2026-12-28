package se.sandr.killcam;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.Point;
import net.runelite.api.Scene;
import net.runelite.api.Tile;
import net.runelite.api.TileItem;
import net.runelite.api.WorldView;

final class ReplayLootCapture {
  private final BitSet changed = new BitSet();
  private final Map<Integer, List<ReplayLoot.Stack>> piles = new HashMap<>();
  private List<ReplayLoot.Stack> snapshot = List.of();
  private int baseX, baseY, plane, count;
  private int focusX, focusY;
  private boolean overflow;
  private Scene scene;

  void reset() {
    scene = null;
    count = 0;
    overflow = false;
    changed.clear();
    piles.clear();
    snapshot = List.of();
  }

  void changed(Tile tile) {
    if (scene == null || tile == null) return;
    Point p = tile.getSceneLocation();
    if (p != null && p.getX() >= 0 && p.getX() < 256 && p.getY() >= 0 && p.getY() < 256)
      changed.set(p.getX() << 8 | p.getY());
  }

  boolean dirty() { return !changed.isEmpty(); }

  List<ReplayLoot.Stack> sample(WorldView view, int level) {
    return sample(view, level, 0, 0);
  }

  List<ReplayLoot.Stack> sample(WorldView view, int level, int playerX, int playerY) {
    if (view == null || view.getScene() == null) {
      reset();
      return snapshot;
    }
    boolean initial = scene != view.getScene() || level != plane || baseX != view.getBaseX() || baseY != view.getBaseY();
    if (!initial && !dirty() && (!overflow || playerX == focusX && playerY == focusY)) return snapshot;
    Tile[][] tiles = CaptureTiles.level(view, level);
    if (tiles == null) {
      reset();
      return snapshot;
    }
    boolean[] updated = {false};
    if (initial) {
      reset();
      scene = view.getScene();
      plane = level;
      baseX = view.getBaseX();
      baseY = view.getBaseY();
    }
    if (!overflow) {
      CaptureTiles.visit(tiles, 0, 0, 255, 255, 256, initial ? null : changed, (x, y, tile) -> {
        if (!overflow && (!initial || tile != null && tile.getItemLayer() != null)) updated[0] |= read(x, y, tile);
      });
    }
    if (overflow) {
      focusX = playerX;
      focusY = playerY;
      prioritize(tiles);
      updated[0] = true;
    }
    changed.clear();
    if (updated[0]) {
      List<ReplayLoot.Stack> items = new ArrayList<>(count);
      for (var pile : piles.values()) items.addAll(pile);
      snapshot = List.copyOf(items);
    }
    return snapshot;
  }

  private void prioritize(Tile[][] tiles) {
    int[] order = new int[Math.min(256, tiles.length) * 256];
    int size = 0;
    for (int x = 0; x < tiles.length && x < 256; x++) {
      if (tiles[x] == null) continue;
      for (int y = 0; y < tiles[x].length && y < 256; y++) {
        Tile tile = tiles[x][y];
        int key = x << 8 | y;
        if (tile == null || tile.getItemLayer() == null && !changed.get(key)) continue;
        int distance = Math.max(Math.abs(baseX + x - focusX), Math.abs(baseY + y - focusY));
        order[size++] = distance << 16 | key;
      }
    }
    java.util.Arrays.sort(order, 0, size);
    piles.clear();
    count = 0;
    overflow = false;
    for (int i = 0; i < size && !overflow; i++) {
      int x = order[i] >> 8 & 255, y = order[i] & 255;
      read(x, y, tiles[x][y]);
    }
  }

  private boolean read(int x, int y, Tile tile) {
    int key = x << 8 | y;
    var old = piles.remove(key);
    if (old != null) count -= old.size();
    List<TileItem> items = tile == null ? null : tile.getGroundItems();
    if (items == null || items.isEmpty()) return old != null;
    Map<Integer, Long> totals = new java.util.LinkedHashMap<>();
    int seen = 0;
    for (TileItem item : items) {
      if (++seen > ReplayLoot.MAX) break;
      int id = item.getId(), amount = item.getQuantity();
      if (id >= 0 && id <= ReplayItems.MAX_ID && amount > 0)
        totals.merge(id, (long)amount, Long::sum);
    }
    List<ReplayLoot.Stack> pile = new ArrayList<>();
    for (var entry : totals.entrySet()) {
      if (count >= ReplayLoot.MAX) {
        overflow = true;
        break;
      }
      pile.add(new ReplayLoot.Stack(baseX + x, baseY + y, entry.getKey(), entry.getValue()));
      count++;
    }
    if (!pile.isEmpty()) piles.put(key, pile);
    return old != null || !pile.isEmpty();
  }
}
