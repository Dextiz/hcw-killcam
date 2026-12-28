package se.sandr.killcam;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class ReplayUiDedupTest {
  @Test public void mirroredBorderKeepsAllEightGoldSegments() {
    for (int[] size : new int[][]{{4,4}, {42,29}, {28,90}, {708,408}}) {
      int w = size[0], h = size[1];
      BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
      Graphics2D g = image.createGraphics();
      try {
        ReplayFrame.border(g, w, h);
      } finally {
        g.dispose();
      }
      int length = Math.min(16, Math.min(w, h) / 4);
      int expected = ReplayFrame.BRASS.getRGB();
      boolean decorated = w >= 200 && h >= 90;
      for (int y : new int[]{1, h - 2})
        for (int i = 1; i <= length; i++) {
          if (!decorated || y == 1 || i > 6) assertEquals(expected, image.getRGB(i, y));
          assertEquals(expected, image.getRGB(w - i - 1, y));
        }
      for (int x : new int[]{1, w - 2})
        for (int i = 1; i <= length; i++) {
          assertEquals(expected, image.getRGB(x, i));
          if (!decorated || x != 1 || i > 7) assertEquals(expected, image.getRGB(x, h - i - 1));
        }
    }
  }

  @Test public void metricIconsKeepDistinctRowsAcrossProfileScales() {
    ReplayProfileCard card = new ReplayProfileCard("Pilot", null, "-");
    Color[] colors = {new Color(0x4567ab), new Color(0x22bb43), new Color(0xdd22e1)};
    card.skillIcon = icon(colors[0]);
    card.bossIcon = icon(colors[1]);
    card.coinIcon = icon(colors[2]);
    for (double scale : new double[]{.55, .65, .85, 1, 1.10}) {
      card.layout(0, 0, scale);
      BufferedImage image = new BufferedImage(card.area.width, card.area.height, BufferedImage.TYPE_INT_RGB);
      Graphics2D g = image.createGraphics();
      try {
        card.paint(g, scale, false);
      } finally {
        g.dispose();
      }
      int[] row = {22,47,73};
      int middle = (int)Math.round(21 * scale) / 2;
      for (int i=0; i<row.length; i++) {
        int x = (int)Math.round(8 * scale) + middle;
        int y = (int)Math.round(row[i] * scale) + middle;
        assertEquals(colors[i].getRGB(), image.getRGB(x,y));
      }
    }
  }

  private static BufferedImage icon(Color color) {
    BufferedImage image = new BufferedImage(21, 21, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = image.createGraphics();
    g.setColor(color);
    g.fillRect(0, 0, 21, 21);
    g.dispose();
    return image;
  }
}
