package se.sandr.killcam;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.UUID;
import java.util.function.Consumer;
import net.runelite.client.ui.FontManager;

final class ReplayCamera {
  private static final int SIZE = ReplayItemPanel.TAB_SIZE;
  private static final Color LAMP_OFF = new Color(0x563325);
  private static final Color[] LAMP = {
      new Color(0xbb2818), new Color(0xd83018), new Color(0xea3c1b), new Color(0xfb522b),
      new Color(0xff6640), new Color(0xff7752), new Color(0xff9267), new Color(0xffad81)
  };
  private static final BufferedImage ICON = icon();
  private final Rectangle area = new Rectangle();
  private final ReplayInbox inbox;
  private final Consumer<UUID> play;
  private final Consumer<Point> saveLocation;
  private UUID pressed;
  private Point location, grab, preview;
  private boolean enabled, altHeld;

  ReplayCamera(ReplayInbox inbox, Consumer<UUID> play, Point location, Consumer<Point> saveLocation) {
    this.inbox = inbox;
    this.play = play;
    this.location = location;
    this.saveLocation = saveLocation;
  }

  void restore(Point value) {
    location = value;
    pressed = null;
    grab = preview = null;
    area.setBounds(0,0,0,0);
  }

  boolean enabled() { return enabled; }

  void enabled(boolean value) {
    enabled = value;
    if (!value) cancelPositioning();
  }

  void alt(boolean held) { altHeld = held && enabled; }

  void cancelPositioning() {
    altHeld = false;
    restore(location);
  }

  private boolean visible(int count) { return enabled && (count > 0 || altHeld || grab != null); }
  boolean visible() { return visible(inbox.count()); }
  boolean contains(Point p) { return visible() && area.contains(p); }

  void press(Point pointer, boolean alt) {
    pressed = inbox.first();
    grab = alt ? new Point(pointer.x - area.x, pointer.y - area.y) : null;
    preview = null;
  }

  void drag(Point pointer, Rectangle canvas) {
    if (grab == null || !visible()) return;
    int x = clamp(pointer.x - grab.x,canvas.width), y = clamp(pointer.y - grab.y,canvas.height);
    if (x == area.x && y == area.y) return;
    preview = new Point(x,y);
    area.setLocation(preview);
  }

  void release(Point p, boolean dismiss) {
    UUID id = pressed;
    pressed = null;
    if (grab != null) {
      boolean inside = contains(p);
      grab = null;
      Point moved = preview;
      preview = null;
      if (dismiss ? !inside : moved == null) return;
      location = dismiss ? null : moved;
      saveLocation.accept(location);
      return;
    }
    if (id == null || !id.equals(inbox.first()) || !contains(p)) return;
    if (dismiss) inbox.dismiss(id);
    else play.accept(id);
  }

  private static int clamp(int value, int extent) {
    return Math.max(0, Math.min(value, extent - SIZE));
  }

  void paint(Graphics2D g, Rectangle canvas, Rectangle replay, Point pointer) {
    paint(g, canvas, replay, pointer, 0, Integer.MAX_VALUE, null);
  }

  void paint(Graphics2D g, Rectangle canvas, Rectangle replay, Point pointer, int headerEnd,
      int controlsTop, Rectangle panel) {
    int width = canvas.width;
    int count = inbox.count();
    if (!visible(count)) { area.setBounds(0,0,0,0); return; }
    Point manual = preview != null ? preview : location;
    int x = manual == null ? Math.max(6,width-276) : manual.x;
    int y = manual == null ? 12 : manual.y;
    if (manual == null && replay != null && replay.intersects(x,y,SIZE,SIZE)) {
      int right = replay.x + replay.width;
      x = Math.max(6, Math.min(width - SIZE - 6, right - 118));
      y = replay.y+5;
      if (x < replay.x + headerEnd && x + SIZE > replay.x || 5 + SIZE > controlsTop
          || panel != null && panel.intersects(x - replay.x, 5, SIZE, SIZE)) {
        int gap = SIZE + 6;
        int bottom = replay.y + replay.height;
        if (replay.x >= SIZE) x = replay.x - gap;
        else if (width - right >= SIZE) x = right + 6;
        else if (canvas.height - bottom >= SIZE) y = bottom + 6;
        else if (replay.y >= SIZE) y = replay.y - gap;
        else if (36 + SIZE <= controlsTop
            && (panel == null || !panel.intersects(replay.width - gap, 36, SIZE, SIZE))) {
          x = right - gap;
          y = replay.y + 36;
        } else {
          area.setBounds(0, 0, 0, 0);
          return;
        }
      }
    }
    x = clamp(x,width);
    y = clamp(y,canvas.height);
    area.setBounds(x,y,SIZE,SIZE);
    boolean hover = pointer != null && area.contains(pointer);
    ReplayItemPanel.tab(g,area,ICON,grab != null || hover && pressed != null,hover,"");
    if (count == 0) g.setColor(LAMP_OFF);
    else {
      double phase = Math.cos((System.nanoTime()%2500000000L)*(2*Math.PI/2500000000L));
      g.setColor(LAMP[(int)Math.round((phase+1)*(LAMP.length-1)/2)]);
    }
    g.fillRect(x+(SIZE-ICON.getWidth()+1)/2+4,y+(SIZE-ICON.getHeight()+1)/2+7,2,2);
    if (count > 1) {
      g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
      g.setFont(FontManager.getRunescapeBoldFont());
      String text = Integer.toString(count);
      int tx = x+SIZE-3-g.getFontMetrics().stringWidth(text), ty = y+13;
      g.setColor(Color.BLACK);
      g.drawString(text,tx-1,ty);
      g.drawString(text,tx+1,ty);
      g.drawString(text,tx,ty-1);
      g.drawString(text,tx,ty+1);
      g.setColor(Color.YELLOW);
      g.drawString(text,tx,ty);
    }
  }

  static BufferedImage icon() {
    String[] pixels = {
      "          #######        ",
      "   #####  #hlmmm#        ",
      "   #hlm# ##lmmbbd#       ",
      "  ##mmb###mmbbbbd######  ",
      " #hlllmlllllllllllllmm## ",
      "#lmmmbbmmbb######bbbmmbd#",
      "#mb####bd##hlmmmb##bbbbd#",
      "#mb#rr#d#llmdbbbmbb#bbbd#",
      "#bb#rr#d#lm######mb#bbbd#",
      "#bd#####lm#twtttc#mb#bbd#",
      "#bddddd#lm#wwtcsc#bb#dbd#",
      "#bdzbbd#mb#ttcssn#bb#dbd#",
      "#bdzbbd#mb#ccssnn#bd#dbd#",
      "#bdzbbdd#b#cssnnn#d#ddbd#",
      "#bdzbbdd#bb######bd#ddbd#",
      "#bdbbddddd##bbbbb##dddbd#",
      " #mbbbddddd######dddbbd# ",
      " #dbbbbbbbbbbbbbbbbdddd# ",
      "  #####################  "
    };
    String colors = "#hlmbdzrtwcsn";
    int[] palette = {
        0xff0f0b09,0xffffdfa1,0xffdba353,0xffab6b31,0xff74411e,0xff402516,0xff93542b,
        0xffb02814,0xff81c4c7,0xffe6ffff,0xff397986,0xff254552,0xff101c26
    };
    BufferedImage image = new BufferedImage(pixels[0].length(),pixels.length,BufferedImage.TYPE_INT_ARGB);
    for (int y=0;y<pixels.length;y++) for (int x=0;x<pixels[y].length();x++) {
      int color = colors.indexOf(pixels[y].charAt(x));
      if (color>=0) image.setRGB(x,y,palette[color]);
    }
    return image;
  }
}
