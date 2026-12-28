package se.sandr.killcam;

import java.awt.*;
import javax.swing.*;
import static javax.swing.JOptionPane.*;
import net.runelite.client.util.LinkBrowser;

final class SharingNotice {
  private static final String GUIDE = "https://github.com/Dextiz/hcw-killcam#how-it-works";
  private static final String INTRO = "<html><body style='width: 312px'>";
  private static final String END = "</body></html>";
  private static final String SERVER = "RuneLite doesn’t verify our server, which sees your <b>IP</b>.";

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
    JButton button = new JButton(title);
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

    static Prompt withHighlights(boolean askToShare) {
      ReleaseHighlights news = new ReleaseHighlights();
      if (!askToShare) return new Prompt(new Object[]{news}, new String[]{"Got it"},
          Style.SHARE, PLAIN_MESSAGE);
      news.setBorder(BorderFactory.createEmptyBorder(0, 0, 12, 0));
      return new Prompt(content(true, true, news), choices(true, true), Style.SHARE, PLAIN_MESSAGE);
    }

    static Prompt viewerOnly() {
      return new Prompt(new Object[]{INTRO
          + "<b>Watch replays without automatic uploads.</b><br>"
          + "Watch both views. Your own 3D replays stay on this device unless you choose Share. "
          + "Your cursor and clicks aren’t recorded. "
          + "No HCW announcements are forwarded.<br><br>" + SERVER + END},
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
    return content(initial, live, null);
  }

  private static Object[] content(boolean initial, boolean live, ReleaseHighlights news) {
    String summary = live
        ? "<b>Auto-share ONLY</b> your HC deaths and HCW kills.<br>"
            + "14s maximum, no video. Public up to <b>7 days</b>.<br><br>"
            + "<b>Real View</b> adds camera, HUD, cursor, clicks, actions and sound IDs. "
            + "Paired recordings enable <b>Split Screen</b>. "
            + "May show names, stats, location, terrain, gear, inventory and bank estimate.<br><br>"
            + "We relay <b>public HCW death notices</b> with names and locations. No other chat.<br>"
            + SERVER
        : "<b>Local test</b> saves replays on this device. Nothing is uploaded. This does not enable live sharing.";
    if (initial && live) {
      summary += "<br><br><b>Viewer only?</b> Open <b>Recent Deaths</b>."
          + "<br><i>But since you never die, this doesn’t matter… Right?</i>";
    }

    JLabel more = new JLabel(INTRO + "<b>Real View</b> · We reconstruct your view from gameplay events and cached assets. "
        + "This includes in-game cursor movement, clicks, menu actions, interface layout and sound effect IDs. "
        + "If both players share an HCW kill, viewers can switch between PK Cam and Death Cam "
        + "or watch both recordings in Split Screen. "
        + "No screen, keystrokes, microphone or chat history.<br><br>"
        + "<b>When</b> · Losing HCW or HCIM status, a confirmed HCGIM life loss "
        + "or an announced HCW PK. Up to 10 seconds before and 4 after.<br><br>"
        + "<b>Replay data</b> · Your name and the names of other combat participants, combat levels, skills, total level, game mode, items and "
        + "quantities, including visible ground items across 59 × 59 tiles. "
        + "The surrounding 9 × 9 chunks can include all four planes, rotations, heights and bridges. "
        + "Auto-sharing requests boss KC and rank once. "
        + "Our server also sees a random session ID.<br><br>"
        + "<b>HCW broadcasts</b> · Selected sharing clients relay the game's public death lines, "
        + "including other players' names, total levels, killers, damage and regions. "
        + "Viewers on regular worlds can opt in. No private, friends or clan chat.<br><br>"
        + "<b>Storage</b> · Downloads stay for up to 7 days. Your deaths and favorites stay until unstarred. "
        + "Other viewers can keep copies.<br><br>"
        + "<b>Viewer only NEVER</b> forwards announcements or uploads automatically. It saves your PKs locally too. "
        + "Confirm a one-time 3D share without your bank estimate. "
        + "Switch modes in Settings &gt; Recording &amp; sharing." + END);
    more.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
    JScrollPane details = new JScrollPane(more, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    details.setPreferredSize(new Dimension(more.getPreferredSize().width + 24, 174));
    details.getVerticalScrollBar().setUnitIncrement(16);
    details.setVisible(false);

    JPanel links = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
    links.setOpaque(false);
    links.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
    if (live) {
      JToggleButton expand = new JToggleButton("What's shared?");
      expand.addActionListener(event -> {
        boolean open = expand.isSelected();
        if (news != null) news.setVisible(!open);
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
    JButton learn = new JButton("Learn how it works");
    learn.addActionListener(event -> LinkBrowser.browse(GUIDE));
    links.add(learn);
    String notice = INTRO + summary + END;
    return news == null ? new Object[]{notice, links, details} : new Object[]{news, notice, links, details};
  }
}
