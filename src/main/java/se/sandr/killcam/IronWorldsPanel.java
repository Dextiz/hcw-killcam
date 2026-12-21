package se.sandr.killcam;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import net.runelite.client.ui.MultiplexingPluginPanel;
import net.runelite.client.ui.PluginPanel;

/** Collapse just this plugin's two existing config rows. The native checkboxes retain all state. */
final class IronWorldsPanel {
  private final Timer discover;
  private final Component game;
  private final KillCamConfig config;
  private Container section;

  IronWorldsPanel(Component game, KillCamConfig config) {
    this.game = game;
    this.config = config;
    discover = new Timer(750, e -> {
      if (section == null || !section.isShowing()) refresh();
    });
  }

  void start() { discover.start(); refresh(); }

  void stop() {
    discover.stop();
    if (section != null) expand(section, true);
    section = null;
  }

  void refresh() {
    if (!discover.isRunning()) return;
    if (section == null || !section.isShowing()) {
      var root = SwingUtilities.getRootPane(game);
      section = root == null ? null : locate(root.getContentPane(), false, 0);
    }
    if (section != null) expand(section, config.watchNormal());
  }

  // RuneLite exposes one level of ConfigSection. Identify our own section by its typed selector.
  // Never rely on row indices or alter another plugin's controls. Unknown layouts stay usable.
  private static Container locate(Container parent, boolean settings, int depth) {
    if (depth > 24 || !settings && !parent.isShowing()) return null;
    if (parent instanceof PluginPanel && !(parent instanceof MultiplexingPluginPanel)) {
      if (!parent.getClass().getName().equals("net.runelite.client.plugins.config.ConfigPanel")) return null;
      settings = true;
    }
    for (int i = 0; i < parent.getComponentCount(); i++) {
      Component child = parent.getComponent(i);
      if (child instanceof JComboBox) {
        if (settings && ((JComboBox<?>)child).getSelectedItem() instanceof KillCamConfig.Audience)
          return parent.getParent();
      } else if (child instanceof Container && !(child instanceof javax.swing.AbstractButton)
          && !(child instanceof javax.swing.text.JTextComponent)) {
        Container found = locate((Container)child, settings, depth + 1);
        if (found != null) return found;
      }
    }
    return null;
  }

  static void expand(Container section, boolean enabled) {
    for (Component row : section.getComponents()) {
      if (!(row instanceof JPanel) || row.isVisible() == enabled) continue;
      for (Component label : ((JPanel) row).getComponents()) {
        if (!(label instanceof JLabel)) continue;
        String text = ((JLabel)label).getText();
        if (!"Hardcore Ironman".equals(text) && !"Hardcore Group Ironman".equals(text)) continue;
        // DynamicGridLayout measures hidden children too.
        row.setPreferredSize(enabled ? null : new Dimension(0, 0));
        row.setVisible(enabled);
        section.revalidate();
        section.repaint();
      }
    }
  }
}
