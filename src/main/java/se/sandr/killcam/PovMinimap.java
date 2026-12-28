package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;

import java.awt.*;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.util.Map;

final class PovMinimap {
  private static final int RES = 4, SIDE = ReplayGround.SIDE * RES;
  private static final int CX = 642, CY = 84;
  private static final Shape DISC = new Ellipse2D.Double(569, 9, 147, 151);
  private static final Shape COMPASS = new Ellipse2D.Double(545, 4, 32, 33);
  private static final int MAX_DOTS = ReplayCrowd.ACTOR_LIMIT + 8;
  private final float[] xs = new float[MAX_DOTS], ys = new float[MAX_DOTS];
  private final boolean[] players = new boolean[MAX_DOTS];
  private final int[] keys = new int[MAX_DOTS];
  private int size;
  private BufferedImage atlas;
  private float x, y;
  private ReplayLoot loot;
  private PovMapArt details;

  static BufferedImage terrain(ReplayGround land, ReplayClip.Location location) {
    BufferedImage image = new BufferedImage(SIDE, SIDE, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = image.createGraphics();
    try {
      g.setColor(new Color(26, 24, 23));
      g.fillRect(0, 0, SIDE, SIDE);
      int[] u = new int[3], v = new int[3];
      for (ReplayGround.Triangle tri : land.triangles) {
        for (int i = 0; i < 3; i++) {
          u[i] = Math.round(tri.points[i][0] * (RES / 128f));
          v[i] = Math.round(tri.points[i][1] * (RES / 128f));
        }
        g.setColor(new Color(tri.color[0]));
        g.fillPolygon(u, v, 3);
      }
      g.setColor(new Color(210, 206, 197));
      for (ReplayLand.TerrainProp prop : land.map.props) {
        int kind = prop.key.type;
        if (prop.below || (kind > 3 && kind != 9)) continue;
        int px = (prop.key.x - location.x + ReplayGround.RADIUS) * RES;
        int py = (prop.key.y - location.y + ReplayGround.RADIUS) * RES;
        int rot = prop.yaw / 512 & 3;
        if (kind == 9) {
          int d = (rot & 1) == 0 ? 0 : 3;
          g.drawLine(px, py + d, px + 3, py + 3 - d);
        } else if (kind == 1 || kind == 3) {
          g.fillRect(px + (rot == 1 || rot == 2 ? 3 : 0), py + (rot < 2 ? 3 : 0), 1, 1);
        } else {
          wall(g, px, py, rot);
          if (kind == 2) wall(g, px, py, (rot + 1) & 3);
        }
      }
      if (land.map.minimap != null) land.map.minimap.terrain(g, RES);
    } finally {
      g.dispose();
    }
    return image;
  }

  private static void wall(Graphics2D g, int x, int y, int rot) {
    if ((rot & 1) == 0) g.fillRect(x + (rot == 0 ? 0 : 3), y, 1, 4);
    else g.fillRect(x, y + (rot == 1 ? 3 : 0), 4, 1);
  }

  void begin(BufferedImage map, float x, float y, ReplayLoot loot, PovMapArt details) {
    this.details = details;
    this.atlas = map;
    this.x = x;
    this.y = y;
    this.loot = loot;
    size = 0;
  }

  void clear() {
    atlas = null;
    loot = null;
    details = null;
    size = 0;
  }

  void repeat() {
    size = 0;
  }

  void actor(float ax, float ay, boolean player, int key) {
    if (atlas == null || size >= MAX_DOTS) return;
    keys[size] = key;
    xs[size] = ax;
    ys[size] = ay;
    players[size++] = player;
  }

  static double angle(int[] cam, int[] map) {
    return ((map.length == 2 ? map[0] : cam.length > 3 ? cam[3] : 0) & 16383)
        * (2 * Math.PI / 16384.);
  }

  static double zoom(int[] map) {
    return map.length == 2 ? map[1] / 256. : 4.;
  }

  static final class FixedClips implements AutoCloseable {
    private static final BufferedImage BLACK = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
    private final Graphics2D disc, compass;

    FixedClips(BufferedImage canvas) {
      disc = canvas.createGraphics();
      PovPaint.pixelHints(disc, true);
      compass = (Graphics2D) disc.create();
      disc.clip(DISC);
      compass.clip(COMPASS);
    }

    @Override public void close() {
      disc.dispose();
      compass.dispose();
    }
  }

  static void paint(
      Graphics2D g,
      Map<Integer, BufferedImage> art,
      Sample sample,
      PovMinimap frame,
      PovLayout layout) {
    paint(g, art, sample, frame, layout, null);
  }

  static void paint(
      Graphics2D g,
      Map<Integer, BufferedImage> art,
      Sample sample,
      PovMinimap frame,
      PovLayout layout,
      FixedClips clips) {
    int[] map = sample.at(MINIMAP), cam = sample.at(CAM);
    double angle = angle(cam, map);
    if (layout == null || layout.shows(PovLayout.MAP)) {
      var m = (Graphics2D) (clips == null ? g : clips.disc).create();
      try {
        if (layout == null) {
          if (clips == null) m.clip(DISC);
        } else {
          int id = PovLayout.MAP, w = layout.w(id), h = layout.h(id);
          m.translate(layout.x(id) + w / 2 - CX, layout.y(id) + h / 2 - CY);
          m.clip(new Ellipse2D.Double(CX - w / 2, CY - h / 2, w, h));
        }
        if (clips == null) {
          m.setColor(Color.BLACK);
          m.fill(m.getClipBounds());
        } else m.drawImage(FixedClips.BLACK, 569, 9, 147, 151, null);
        if (map.length == 2 && map[1] > 0) {
          if (frame != null && frame.atlas != null)
            frame.drawMap(m, art, angle, zoom(map), sample.at(DEST), sample.at(DOTS), sample.t);
          if (clips != null) m.setClip(null);
          m.setColor(Color.WHITE);
          m.fillRect(CX - 1, CY - 1, 3, 3);
        }
      } finally {
        m.dispose();
      }
    }
    if (layout != null && !layout.shows(PovLayout.COMPASS)) return;
    BufferedImage compass = art.get(169);
    if (compass != null) {
      Graphics2D c = (Graphics2D) (clips == null ? g : clips.compass).create();
      try {
        if (layout == null) {
          if (clips == null) c.clip(COMPASS);
          c.translate(561, 20);
        } else {
          int id = PovLayout.COMPASS;
          int x = layout.x(id), y = layout.y(id), w = layout.w(id), h = layout.h(id);
          c.clip(new Ellipse2D.Double(x, y, w, h));
          c.translate(x + w / 2, y + h / 2);
        }
        c.rotate(angle);
        c.drawImage(compass, -25, -25, null);
      } finally {
        c.dispose();
      }
    }
  }

  private void drawMap(
      Graphics2D g,
      Map<Integer, BufferedImage> art,
      double angle,
      double zoom,
      int[] dest,
      int[] dots,
      int t) {
    var old = g.getTransform();
    g.translate(CX, CY);
    g.rotate(angle);
    g.scale(zoom / RES, -zoom / RES);
    g.translate(-RES * x, -RES * y);
    g.drawImage(atlas, 0, 0, null);
    g.setTransform(old);
    double c = Math.cos(angle) * zoom, s = Math.sin(angle) * zoom;
    if (details != null) details.symbols(g, CX, CY, x, y, c, s);
    if (loot != null)
      for (ReplayLoot.Drop drop : loot.drops)
        if (drop.visible(t)) {
          float dx = drop.tile / ReplayLoot.SIDE + .5f - x,
              dy = drop.tile % ReplayLoot.SIDE + .5f - y;
          dot(g, art.get(300), c * dx + s * dy, s * dx - c * dy, Color.RED);
        }
    for (int i = 0; i < size; i++) {
      double dx = xs[i] - x, dy = ys[i] - y;
      if (players[i] && Math.abs(dx) + Math.abs(dy) < .01) continue;
      int icon = players[i] ? PovDots.sprite(dots, keys[i]) : 1;
      dot(
          g,
          art.get(PovFixed.sprite(300, icon)),
          c * dx + s * dy,
          s * dx - c * dy,
          icon == 1
              ? Color.YELLOW
              : icon == 3
                  ? Color.GREEN
                  : icon == 4
                      ? Color.CYAN
                      : icon == 5 ? Color.MAGENTA : icon == 6 ? Color.ORANGE : Color.WHITE);
    }
    if (dest.length == 2) {
      double dx = dest[0] / 128., dy = dest[1] / 128.;
      int mx = CX + (int) Math.round(c * dx + s * dy), my = CY + (int) Math.round(s * dx - c * dy);
      BufferedImage flag = art.get(422);
      PovPaint.center(g, flag, mx, my);
    }
  }

  private static void dot(
      Graphics2D g, BufferedImage sprite, double dx, double dy, Color fallback) {
    int mx = CX + (int) Math.round(dx), my = CY + (int) Math.round(dy);
    if (sprite != null) PovPaint.center(g, sprite, mx, my);
    else {
      g.setColor(fallback);
      g.fillRect(mx - 1, my - 1, 3, 3);
    }
  }
}
