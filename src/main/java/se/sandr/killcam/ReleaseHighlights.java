package se.sandr.killcam;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.GridLayout;
import java.awt.image.BufferedImage;
import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import net.runelite.client.ui.FontManager;
import net.runelite.client.util.ImageUtil;

final class ReleaseHighlights extends JPanel {
  static final String SEEN_KEY = "releaseNotes20Seen";
  private static final Color GOLD = new Color(0xe8b863);
  private static final Color INK = new Color(0x1d1c1a);
  private static final String ICONS = "/net/runelite/client/plugins/";

  ReleaseHighlights() {
    super(new BorderLayout(0, 5));
    setOpaque(false);
    JPanel banner = new JPanel(new BorderLayout(12, 0));
    banner.setOpaque(true);
    banner.setBackground(INK);
    banner.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 2, 0, GOLD),
        BorderFactory.createEmptyBorder(3, 10, 4, 12)));
    banner.add(new JLabel(new ImageIcon(ImageUtil.loadImageResource(KillCamPlugin.class, "history-icon.png"))),
        BorderLayout.WEST);
    JPanel heading = new JPanel(new GridLayout(2, 1));
    heading.setOpaque(false);
    JLabel title = new JLabel("HC Kill Cam  ·  Real View Preview");
    title.setFont(FontManager.getRunescapeBoldFont().deriveFont(18f));
    title.setForeground(GOLD);
    heading.add(title);
    JLabel version = new JLabel("Game events + cache. No screen recording.");
    version.setForeground(Color.WHITE);
    heading.add(version);
    banner.add(heading);
    add(banner, BorderLayout.NORTH);

    JPanel grid = new JPanel(new GridLayout(1, 2, 3, 3));
    grid.setOpaque(false);
    grid.add(item(ReplayCamera.icon(), "Real View", "Near 1:1 player POV."));
    grid.add(item(icon(ICONS + "worldhopper/icon.png"), "3D Replay", "Free camera."));
    add(grid, BorderLayout.CENTER);
  }

  private static BufferedImage icon(String path) {
    try {
      BufferedImage image = ImageUtil.loadImageResource(FontManager.class, path);
      return ImageUtil.resizeImage(image, 25, 25, true);
    } catch (RuntimeException missing) {
      return null;
    }
  }

  private static JPanel item(BufferedImage icon, String name, String detail) {
    JPanel row = new JPanel(new BorderLayout(7, 0));
    row.setOpaque(true);
    row.setBackground(new Color(0x202020));
    row.setBorder(BorderFactory.createEmptyBorder(4, 7, 4, 8));
    JLabel picture = new JLabel("", SwingConstants.CENTER);
    if (icon != null) picture.setIcon(new ImageIcon(icon));
    picture.setPreferredSize(new java.awt.Dimension(29, 30));
    row.add(picture, BorderLayout.WEST);
    JPanel lines = new JPanel(new GridLayout(2, 1, 0, 1));
    lines.setOpaque(false);
    JLabel label = new JLabel(name);
    label.setFont(FontManager.getRunescapeBoldFont().deriveFont(16f));
    label.setForeground(GOLD);
    lines.add(label);
    JLabel body = new JLabel(detail);
    body.setForeground(new Color(0xe3e3e3));
    lines.add(body);
    row.add(lines);
    return row;
  }
}
