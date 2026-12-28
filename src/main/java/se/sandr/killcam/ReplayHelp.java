package se.sandr.killcam;

import static java.lang.Math.*;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import net.runelite.client.ui.FontManager;

final class ReplayHelp {
  private static final Font TITLE = FontManager.getRunescapeBoldFont().deriveFont(20f);
  private static final Font LABEL = FontManager.getRunescapeBoldFont().deriveFont(16f);
  private static final Font BODY = FontManager.getRunescapeFont().deriveFont(16f);
  private static final Font SMALL = BODY.deriveFont(12f);
  private static final Color STRIPE = new Color(0x2a241d), LINE = new Color(0x604f37);
  private static final Color KEY = new Color(0xffcc63);
  private static final int WIDTH = 316, ROW = 20, START = 34, END = 9, GAP = 4;
  private static final String[][] CAMERA = {
    {"3D camera"},
    {"Rotate", "Drag the scene"},
    {"Pan", "Shift + drag"},
    {"Zoom", "Mouse wheel"},
    {"Reset camera", "Double-click mouse wheel", "Double-click wheel"}
  };
  private static final String[][] PLAYBACK = {
    {"Playback"},
    {"Play or pause", "Bottom-left button", "Bottom left"},
    {"Seek", "Click or drag the timeline", "Drag timeline"},
    {"Mute / unmute", "Click the speaker", "Click speaker"},
    {"Replay volume", "Drag the slider or scroll over it", "Drag or scroll"},
    {"Examine", "Right-click a player, NPC or item", "Right-click"}
  };

  private final List<String[]> lines = new ArrayList<>();
  private final boolean threeD, switchable, collapsed, cameraIcon;
  private BufferedImage panel;
  private int top, visible, lineHeight;
  private boolean dirty = true;

  ReplayHelp(boolean threeD, boolean switchable, boolean collapsed, boolean cameraIcon) {
    this(threeD, switchable, collapsed, cameraIcon, false);
  }

  ReplayHelp(boolean threeD, boolean switchable, boolean collapsed, boolean cameraIcon, boolean paired) {
    this.threeD = threeD;
    this.switchable = switchable;
    this.collapsed = collapsed;
    this.cameraIcon = cameraIcon;
    if (switchable && paired) {
      row("Player cameras", "PK Cam / Death Cam", "PK / Death");
      row("Both recordings", "Click Split Screen", "Split");
    } else if (switchable)
      row(threeD ? "Player's view" : "Free camera", threeD ? "Click Real View" : "Click 3D Replay");
    if (threeD) add(CAMERA);
    add(PLAYBACK);
    if (threeD)
      row("Items and stats", collapsed ? "Click + next to the name" : "Use the side tabs",
          collapsed ? "Click +" : "Side tabs");
    row("Window");
    row("Resize", "Drag the bottom-right corner", "Drag lower right");
    if (cameraIcon) row("Show camera icon", "Hold Alt");
    row(cameraIcon ? "Move window or icon" : "Move window", "Alt + drag");
    row("Reset position", "Alt + right-click");
    row("Close replay", "Click X");
  }

  private void row(String... values) { lines.add(values); }

  private void add(String[][] group) {
    for (String[] row : group) lines.add(row);
  }

  boolean matches(boolean free, boolean both, boolean minimized, boolean icon) {
    return threeD == free && switchable == both && collapsed == minimized && cameraIcon == icon;
  }

  void scroll(int clicks) {
    int next =
        (int) max(0, min((long) top + (visible > 2 ? 2L : 1L) * clicks, lines.size() - visible));
    if (top != next) {
      top = next;
      dirty = true;
    }
  }

  void paint(
      Graphics2D g,
      Rectangle canvas,
      Rectangle window,
      Rectangle help,
      Rectangle bar,
      Rectangle hit) {
    int width = min(WIDTH, canvas.width - 2 * GAP);
    int row = width < 255 ? 34 : ROW;
    int full = START + lines.size() * row + END;
    int x, y, room;
    int right = window.x + window.width;
    if (window.x >= width + 2 * GAP || canvas.width - right >= width + 2 * GAP) {
      x = window.x >= width + 2 * GAP ? window.x - GAP - width : right + GAP;
      room = canvas.height - 2 * GAP;
      y = max(GAP, min(window.y, canvas.height - GAP - full));
    } else {
      x = max(GAP, min(right - GAP - width, canvas.width - GAP - width));
      int below = window.y + help.y + help.height + GAP;
      int above = window.y - 2 * GAP;
      int inside = window.y + bar.y - below - GAP;
      int outside = canvas.height - (window.y + window.height) - 2 * GAP;
      room = max(inside, max(above, outside));
      if (inside >= full || inside == room) {
        y = below;
      } else if (above == room) {
        y = window.y - GAP - min(room, full);
      } else {
        y = window.y + window.height + GAP;
      }
      if (room < row + 10) {
        y = below;
        room = canvas.height - y - GAP;
      }
    }
    if (row == ROW) row = max(18, min(ROW, (room - START - END) / lines.size()));
    boolean compact = room < START + 2 * row + END;
    int start = compact ? 5 : START;
    int end = compact ? 5 : END;
    if (width < 126 || room < start + row + end) {
      hit.setBounds(0, 0, 0, 0);
      return;
    }
    visible = min(lines.size(), (room - start - end) / row);
    top = min(top, lines.size() - visible);
    if (lineHeight != row) {
      lineHeight = row;
      dirty = true;
    }
    int height = start + visible * row + end;
    hit.setBounds(x, y, width, height);
    if (panel == null || panel.getWidth() != width || panel.getHeight() != height) {
      panel = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
      dirty = true;
    }
    if (dirty) {
      Graphics2D art = panel.createGraphics();
      try {
        draw(art, width, height, row, start);
      } finally {
        art.dispose();
      }
      dirty = false;
    }
    g.setColor(ReplayFrame.INK);
    g.fillRect(x + 2, y + 2, width, height);
    g.drawImage(panel, x, y, null);
  }

  private static void title(Graphics2D g, int width) {
    g.setColor(ReplayFrame.DARK);
    g.fillRect(4, 4, width - 8, 25);
    String title = width < 164 ? "Controls" : "Replay controls";
    g.setFont(width < 164 ? LABEL : TITLE);
    int start = (width - g.getFontMetrics().stringWidth(title)) / 2;
    if (start > 28) {
      rule(g, 14, start - 10, 16);
      rule(g, width - start + 9, width - 15, 16);
      ReplayFrame.jewel(g, 14, 16, 4, false);
      ReplayFrame.jewel(g, width - 15, 16, 4, false);
    }
    PovHud.text(g, title, start, 22, ReplayFrame.LIGHT);
  }

  private void draw(Graphics2D g, int width, int height, int rowHeight, int start) {
    ReplayFrame.crisp(g);
    ReplayFrame.panel(g, 0, 0, width, height);
    if (start == START) title(g, width);
    boolean scroll = visible < lines.size();
    int right = width - (scroll ? 21 : 13);
    for (int i = 0; i < visible; i++) {
      String[] row = lines.get(top + i);
      int y = start + i * rowHeight;
      if (row.length == 1) {
        g.setFont(LABEL);
        ReplayFrame.jewel(g, 15, y + 10, 4, false);
        PovHud.text(g, row[0], 24, y + 15, KEY);
        rule(g, 33 + g.getFontMetrics().stringWidth(row[0]), right, y + 10);
        continue;
      }
      if ((top + i) % 2 == 0) {
        g.setColor(STRIPE);
        g.fillRect(7, y, right - 1, rowHeight);
      }
      boolean stacked = rowHeight > ROW;
      String action = row[0];
      String input = width < 206 && row.length > 2 ? row[2] : row[1];
      Font label = LABEL, body = BODY;
      if (stacked) {
        if (g.getFontMetrics(label).stringWidth(action) > right - 13) label = SMALL;
        if (g.getFontMetrics(body).stringWidth(input) > right - 13) body = SMALL;
      } else if (g.getFontMetrics(label).stringWidth(action)
              + g.getFontMetrics(body).stringWidth(input)
          > right - 22) {
        body = SMALL;
      }
      g.setFont(label);
      int baseline = y + (stacked ? 14 : 5 + rowHeight / 2);
      PovHud.text(g, action, 13, baseline, ReplayFrame.IVORY);
      g.setFont(body);
      PovHud.text(
          g,
          input,
          right - g.getFontMetrics().stringWidth(input),
          stacked ? y + 29 : baseline,
          KEY);
    }
    if (scroll) {
      int track = visible * rowHeight;
      int grip = max(6, track * visible / lines.size());
      int offset = top * (track - grip) / (lines.size() - visible);
      g.setColor(ReplayFrame.INK);
      g.fillRect(width - 13, start, 6, track);
      ReplayProfileCard.inset(
          g, width - 12, start + offset, 4, grip, ReplayFrame.BRASS, ReplayFrame.LIGHT, LINE);
    }
  }

  private static void rule(Graphics2D g, int left, int right, int y) {
    if (right <= left) return;
    g.setColor(ReplayFrame.INK);
    g.drawLine(left, y + 1, right, y + 1);
    g.setColor(LINE);
    g.drawLine(left, y, right, y);
  }
}
