package se.sandr.killcam;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.ContainerAdapter;
import java.awt.event.ContainerEvent;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import net.runelite.client.ui.MultiplexingPluginPanel;

/** Follow settings navigation, including a rebuild while our settings are already open. */
final class IronWorldsPanel extends ContainerAdapter {
  private final KillCamConfig config;
  private Container sidebar, stack, form, section;

  IronWorldsPanel(KillCamConfig config) {
    this.config = config;
  }

  void start(Container sidebar) {
    stop();
    if (sidebar == null) return;
    this.sidebar = sidebar;
    sidebar.addContainerListener(this);
    for (Component child : sidebar.getComponents()) watchSettings(child);
  }

  void stop() {
    if (sidebar != null) sidebar.removeContainerListener(this);
    sidebar = null;
    detachSettings();
  }

  private void detachSettings() {
    if (stack != null) stack.removeContainerListener(this);
    stack = null;
    detachForm();
  }

  private void detachForm() {
    if (form != null) form.removeContainerListener(this);
    form = null;
    if (section != null) expand(section, true);
    section = null;
  }

  @Override public void componentAdded(ContainerEvent e) {
    if (e.getContainer() == sidebar) watchSettings(e.getChild());
    else if (e.getContainer() == stack || e.getContainer() == form) watchSection(e.getChild());
  }

  @Override public void componentRemoved(ContainerEvent e) {
    if (e.getContainer() == sidebar && stack != null && SwingUtilities.isDescendingFrom(stack, e.getChild()))
      detachSettings();
    else if (e.getContainer() == stack && form != null && SwingUtilities.isDescendingFrom(form, e.getChild()))
      detachForm();
    else if (e.getContainer() == form && section != null && SwingUtilities.isDescendingFrom(section, e.getChild()))
      section = null; // Keep watching the same form when RuneLite replaces its rows.
  }

  private void watchSettings(Component child) {
    // The configuration tab is itself a PluginPanel. Its nested stack receives each ConfigPanel.
    if (!child.getClass().getName().equals("net.runelite.client.plugins.config.TopLevelConfigPanel")) return;
    Container next = find(child, true);
    if (next == null || next == stack) return;
    detachSettings();
    stack = next;
    stack.addContainerListener(this);
    // The first card is RuneLite's plugin list, never a settings form.
    for (int i = 1; i < stack.getComponentCount(); i++) watchSection(stack.getComponent(i));
  }

  private void watchSection(Component child) {
    Container rows = find(child, false);
    if (rows == null || rows.getParent() == null || rows.getParent().getParent() == null) return;
    Container next = rows.getParent().getParent();
    if (form != next) {
      detachForm();
      form = next;
      form.addContainerListener(this);
    }
    section = rows;
    refresh();
  }

  // A collapsed section is initially invisible. Match our own enum, even before first paint.
  private static Container find(Component node, boolean navigation) {
    if (navigation && node instanceof MultiplexingPluginPanel) return (Container) node;
    if (node instanceof JComboBox) {
      JComboBox<?> box = (JComboBox<?>) node;
      return !navigation && box.getItemCount() > 0 && box.getItemAt(0) instanceof KillCamConfig.Audience
          && box.getParent() != null ? box.getParent().getParent() : null;
    }
    if (node instanceof Container && !(node instanceof javax.swing.AbstractButton)
        && !(node instanceof javax.swing.text.JTextComponent)) {
      for (Component child : ((Container) node).getComponents()) {
        Container match = find(child, navigation);
        if (match != null) return match;
      }
    }
    return null;
  }

  void refresh() {
    if (section != null) expand(section, config.watchNormal());
  }

  static void expand(Container section, boolean enabled) {
    boolean changed = false;
    for (Component row : section.getComponents()) {
      if (!(row instanceof JPanel) || row.isVisible() == enabled) continue;
      boolean iron = false, checkbox = false;
      for (Component child : ((JPanel) row).getComponents()) {
        if (child instanceof JCheckBox) checkbox = true;
        if (child instanceof JLabel) {
          String text = ((JLabel) child).getText();
          if ("Hardcore Ironman".equals(text) || "Hardcore Group Ironman".equals(text)) iron = true;
        }
      }
      if (!iron || !checkbox) continue;
      // DynamicGridLayout measures hidden children too. Keep the original boxes and their values.
      row.setPreferredSize(enabled ? null : new Dimension(0, 0));
      row.setVisible(enabled);
      changed = true;
    }
    if (changed) {
      section.revalidate();
      section.repaint();
    }
  }
}
