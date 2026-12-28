package se.sandr.killcam;

import static java.lang.Math.*;
import static se.sandr.killcam.ReplayFrame.*;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import net.runelite.client.ui.FontManager;

final class ReplayBar {
  private static final Font LABEL = FontManager.getRunescapeBoldFont().deriveFont(16f);
  private static final Font SMALL = LABEL.deriveFont(12f);
  final Rectangle play, timeline, speaker, slider, label;
  final int trackStart, trackWidth;
  private final int start, span;

  ReplayBar(Rectangle bar, Rectangle grip) {
    int right = bar.intersects(grip) ? grip.x : bar.x + bar.width;
    int room = max(0, right - bar.x);
    int key = min(38, room / 5);
    int text = room >= 480 && bar.height >= 20 ? 40 : 0;
    int width = min(116, room / 5);
    label = new Rectangle(right - text, bar.y, text, bar.height);
    slider = new Rectangle(label.x - width, bar.y, width, bar.height);
    speaker = new Rectangle(slider.x - key, bar.y, key, bar.height);
    play = new Rectangle(bar.x, bar.y, key, bar.height);
    timeline = new Rectangle(bar.x + key, bar.y, max(0, speaker.x - bar.x - key), bar.height);
    trackStart = timeline.x + min(8, timeline.width / 2);
    trackWidth = max(0, timeline.width - 16);
    int pad = min(8, width / 4);
    start = slider.x + pad;
    span = width - 2 * pad;
  }

  int offset(int time, int duration) {
    return duration == 0 ? 0 : (int) round(trackWidth * (double) time / duration);
  }

  int timeAt(int x, int duration) {
    double fraction = max(0., min(1., (x - trackStart) / (double) max(1, trackWidth)));
    return (int) round(duration * fraction);
  }

  int level(int x) {
    return round(100f * max(0, min(span, x - start)) / max(1, span));
  }

  void paintVolume(Graphics2D g, int volume, boolean available, boolean hover, boolean down, boolean dragging) {
    int cy = speaker.y + speaker.height / 2;
    if (speaker.height < 8 || speaker.width < 12) return;
    if (speaker.height >= 20 && speaker.width >= 24)
      key(g, speaker.x + 2, speaker.y + 2, speaker.width - 4, speaker.height - 4,
          false, available && hover, down, false);
    int x = speaker.x + speaker.width / 2;
    boolean compact = speaker.height < 22 || speaker.width < 30;
    for (int shadow = 1; shadow >= 0; shadow--) {
      int y = cy + shadow + (down ? 1 : 0);
      g.setColor(shadow != 0 ? INK : !available ? Color.GRAY : hover ? LIGHT : IVORY);
      int size = compact ? 3 : 7;
      g.fillRect(x - size - 2, y - size / 2, size, size / 2 * 2 + 1);
      for (int i = 0; i <= size; i++) g.fillRect(x - size - 1 + i, y - i, 1, i * 2 + 1);
      if (!available) {
        g.drawLine(x + 1, y, x + size, y);
      } else if (volume == 0) {
        if (shadow == 0) g.setColor(hover ? LIGHT : FIRE);
        int r = compact ? 1 : 3;
        for (int u = x + 1; u <= x + (compact ? 1 : 2); u++) {
          g.drawLine(u, y - r, u + 2 * r, y + r);
          g.drawLine(u, y + r, u + 2 * r, y - r);
        }
      } else {
        int waves = compact ? 1 : (3 * volume + 99) / 100;
        if (shadow == 0) g.setColor(hover ? LIGHT : BRASS);
        for (int i = 0; i < waves; i++) {
          int r = 3 + i * 3;
          g.drawArc(x - r - 1, y - r, r * 2, r * 2, -48, 96);
          if (!compact) g.drawArc(x - r, y - r, r * 2, r * 2, -48, 96);
        }
      }
    }
    if (available) {
      timeline(g, start, cy, span, min(12, slider.height), 0, round(span * volume / 100f), dragging);
      if (label.isEmpty()) return;
    }
    int left = available ? label.x : slider.x;
    int width = label.x + label.width - left;
    if (label.height < 16 || width < 36) return;
    g.setFont(width < 64 && !available ? SMALL : LABEL);
    var metrics = g.getFontMetrics();
    String text = available ? volume + "%" : "No audio";
    int pixels = metrics.stringWidth(text);
    if (pixels <= width)
      PovHud.text(g, text, left + (width - pixels) / 2, cy + metrics.getAscent() - metrics.getHeight() / 2,
          available ? LIGHT : IVORY);
  }
}
