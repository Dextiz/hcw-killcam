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

/** Client thread only. Invalidate the affected tile and read the finished pile after the event. */
final class ReplayLootCapture {
  private final BitSet changed = new BitSet();
  private final Map<Integer, List<ReplayLoot.Stack>> piles = new HashMap<>();
  private List<ReplayLoot.Stack> snapshot = List.of();
  private int baseX, baseY, plane, count;
  private Scene scene;

  void reset() {
    scene = null;
    count = 0;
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
    if (view == null || view.getScene() == null) {
      reset();
      return snapshot;
    }
    boolean initial = scene != view.getScene() || level != plane || baseX != view.getBaseX() || baseY != view.getBaseY();
    if (!initial && !dirty()) return snapshot;
    Tile[][][] all = view.getScene().getTiles();
    if (all == null || level < 0 || level >= all.length || all[level] == null) {
      reset();
      return snapshot;
    }
    Tile[][] tiles = all[level];
    boolean updated = false;
    if (initial) {
      reset();
      scene = view.getScene();
      plane = level;
      baseX = view.getBaseX();
      baseY = view.getBaseY();
      for (int x = 0; x < tiles.length && x < 256; x++) {
        if (tiles[x] == null) continue;
        for (int y = 0; y < tiles[x].length && y < 256; y++) {
          Tile tile = tiles[x][y];
          if (tile != null && tile.getItemLayer() != null) updated |= read(x, y, tile);
        }
      }
    } else {
      for (int i = changed.nextSetBit(0); i >= 0; i = changed.nextSetBit(i + 1)) {
        int x = i >>> 8, y = i & 255;
        if (x < tiles.length && tiles[x] != null && y < tiles[x].length)
          updated |= read(x, y, tiles[x][y]);
      }
      changed.clear();
    }
    if (updated) {
      List<ReplayLoot.Stack> items = new ArrayList<>(count);
      for (var pile : piles.values()) items.addAll(pile);
      snapshot = List.copyOf(items);
    }
    return snapshot;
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
      if (count >= ReplayLoot.MAX) break;
      pile.add(new ReplayLoot.Stack(baseX + x, baseY + y, entry.getKey(), entry.getValue()));
      count++;
    }
    if (!pile.isEmpty()) piles.put(key, pile);
    return old != null || !pile.isEmpty();
  }
}
