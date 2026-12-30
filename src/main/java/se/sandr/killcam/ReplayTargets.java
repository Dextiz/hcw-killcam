package se.sandr.killcam;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.*;
import static se.sandr.killcam.ReplayGround.*;

/** One raster's pick indices and actors. The presenter exchanges the entire object with the renderer. */
final class ReplayTargets {
  // Positive picks are actors, negative picks are complemented ground tiles.
  final short[] pixels;
  Map<Integer, String> items = Map.of();
  int width;
  interface Label { void paint(java.awt.Graphics2D g, float ratio); }
  final List<Label> labels = new ArrayList<>();
  private final int[] models = new int[256], levels = new int[256];
  private final long[] tiles = new long[256];
  private final String[] names = new String[256];
  private int count;

  ReplayTargets(int capacity) { pixels = new short[capacity]; }

  void reset(int size) {
    Arrays.fill(pixels, 0, size, (short) 0);
    Arrays.fill(names, 0, count + 1, null);
    labels.clear();
    count = 0;
  }

  int actor(int model, String name, float x, float y, int level) {
    if (count == 255) return 0;
    int index = ++count;
    models[index] = model;
    levels[index] = level;
    names[index] = name;
    tiles[index] = PovPaint.key((int) Math.floor(x), (int) Math.floor(y));
    return index;
  }

  List<String> inspect(Point mouse, Rectangle image, int width, int height, ReplayClip clip, int time) {
    int x = sample(mouse.x - image.x, image.width, width);
    int y = sample(mouse.y - image.y, image.height, height), front = pixels[x + y * width];
    if (front == 0) return List.of();
    var lines = new ArrayList<String>();
    int tile = ~front;
    if (front > 0) {
      lines.add(label(front));
      for (int i = 1; i <= count; i++)
        if (i != front && tiles[i] == tiles[front]) lines.add(label(i));
      var base = clip.location(clip.sceneAt(time));
      int row = (int) tiles[front] - base.y + RADIUS;
      if (row < 0 || row >= SIDE) return lines;
      tile = ((int) (tiles[front] >> 32) - base.x + RADIUS) * SIDE + row;
    }
    for (var d : clip.loot.drops) if (d.tile == tile && d.visible(time)) {
      lines.add(item(items, d.id, d.amount));
    }
    return lines;
  }

  static String item(Map<Integer, String> items, int id, long amount) {
    String name = PovOptions.plain(items.get(id));
    return "Examine " + (name == null ? "Item #" + id : name)
        + (amount == 1 ? "" : String.format(Locale.ROOT, " (%,d)", amount));
  }

  private static int sample(int pixel, int span, int nativeSize) {
    return (int) (((2L * pixel + 1) * nativeSize - 1) / (2L * span));
  }

  private String label(int index) {
    String name = PovOptions.plain(names[index]);
    if (name == null || name.isBlank()) name = models[index] < 0 ? "Player" : "NPC #" + models[index];
    return "Examine " + name + (levels[index] > 0 ? "  (level-" + levels[index] + ")" : "");
  }
}
