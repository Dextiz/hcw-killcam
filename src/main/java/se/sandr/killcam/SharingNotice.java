package se.sandr.killcam;

import java.awt.*;
import javax.swing.*;
import static javax.swing.JOptionPane.*;
import net.runelite.client.util.LinkBrowser;

final class SharingNotice {
  private static final String GUIDE = "https://github.com/Dextiz/hcw-killcam#how-it-works";
  private static final String INTRO = "<html><body style='width: 312px'>";
  private static final String END = "</body></html>";
  private static final java.util.ResourceBundle TEXT = KillCamPlugin.table("notices.properties");

  static String text(String key) { return TEXT.getString(key); }

  private SharingNotice() {}

  static String acceptanceKey(boolean live) {
    return live ? "sceneSharing300Accepted" : "localRecording200Accepted";
  }

  static void recordChoice(boolean live, boolean accepted, java.util.function.BiConsumer<String, Boolean> save) {
    save.accept("realViewAndHcwNotices200Accepted", false);
    save.accept(acceptanceKey(true), live && accepted);
    if (!live) save.accept(acceptanceKey(false), accepted);
  }

  static String[] choices(boolean initial, boolean live) {
    String action = live ? (initial ? "Accept sharing and start viewing" : "Accept sharing") : "Enable local test";
    return initial ? new String[]{action} : new String[]{action, "Cancel"};
  }

  enum Style {
    SHARE(0xe8b863, 0x23180d), VIEWER(0xd2d2d2, 0x202020), CANCEL(0x356683, 0xffffff);

    final Color background, foreground;
    Style(int background, int foreground) {
      this.background = new Color(background);
      this.foreground = new Color(foreground);
    }
  }

  static JButton action(String title, Style style, boolean large) {
    var button = new JButton(title);
    button.setOpaque(true);
    button.setBackground(style.background);
    button.setForeground(style.foreground);
    button.setFont(button.getFont().deriveFont(Font.BOLD, large ? 16f : 14f));
    button.setMargin(new Insets(large ? 9 : 7, 8, large ? 9 : 7, 8));
    button.setAlignmentX(Component.CENTER_ALIGNMENT);
    button.setMaximumSize(new Dimension(Integer.MAX_VALUE, button.getPreferredSize().height));
    return button;
  }

  static final class Prompt {
    final JOptionPane pane;
    final JButton accept, cancel;
    final JPanel footer = new JPanel(new GridLayout(1, 0, 8, 0));

    Prompt(boolean initial, boolean live) {
      this(content(initial, live), choices(initial, live), Style.SHARE, INFORMATION_MESSAGE);
    }

    static Prompt viewerOnly() {
      return new Prompt(new Object[]{INTRO + text("viewer") + END},
          new String[]{"Viewer only", "Cancel"}, Style.VIEWER, INFORMATION_MESSAGE);
    }

    private Prompt(Object[] message, String[] options, Style style, int type) {
      pane = new JOptionPane(message, type,
          DEFAULT_OPTION, null, new Object[0], null);
      accept = action(options[0], style, true);
      accept.setDefaultCapable(false);
      accept.addActionListener(event -> pane.setValue(OK_OPTION));
      footer.setBorder(BorderFactory.createEmptyBorder(0, 12, 12, 12));
      footer.add(accept);
      cancel = options.length == 1 ? null : action(options[1], Style.CANCEL, true);
      if (cancel != null) {
        cancel.addActionListener(event -> pane.setValue(CANCEL_OPTION));
        footer.add(cancel);
      }
    }

    boolean show(Component owner, String title) {
      JDialog dialog = pane.createDialog(owner, title);
      try {
        dialog.getContentPane().add(footer, BorderLayout.SOUTH);
        dialog.getRootPane().setDefaultButton(cancel);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return Integer.valueOf(OK_OPTION).equals(pane.getValue());
      } finally {
        dialog.dispose();
      }
    }
  }

  static Object[] content(boolean initial, boolean live) {
    String summary = text(live ? "sharing" : "local");
    if (initial && live) summary += text("first");

    var more = new JLabel(INTRO + text("details") + END);
    more.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
    var details = new JScrollPane(more, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    details.setPreferredSize(new Dimension(more.getPreferredSize().width + 24, 174));
    details.getVerticalScrollBar().setUnitIncrement(16);
    details.setVisible(false);

    var links = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
    links.setOpaque(false);
    links.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
    if (live) {
      var expand = new JToggleButton("What's shared?");
      expand.addActionListener(event -> {
        boolean open = expand.isSelected();
        details.setVisible(open);
        if (open) details.getVerticalScrollBar().setValue(0);
        expand.setText(open ? "Hide details" : "What's shared?");
        for (Container parent = more.getParent(); parent != null && !(parent instanceof Window);
            parent = parent.getParent()) parent.invalidate();
        Window window = SwingUtilities.getWindowAncestor(links);
        if (window instanceof JDialog) {
          window.pack();
          window.setLocationRelativeTo(window.getOwner());
        }
      });
      links.add(expand);
      links.add(Box.createHorizontalStrut(6));
    }
    var learn = new JButton("Learn how it works");
    learn.addActionListener(event -> LinkBrowser.browse(GUIDE));
    links.add(learn);
    String notice = INTRO + summary + END;
    return new Object[]{notice, links, details};
  }
}
