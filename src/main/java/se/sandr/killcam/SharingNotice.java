package se.sandr.killcam;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.Window;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import net.runelite.client.util.LinkBrowser;

/** No consent changes until the parent dialog's explicit action is chosen. */
final class SharingNotice {
  private static final String GUIDE = "https://github.com/Dextiz/hcw-killcam#how-it-works";
  private static final String INTRO = "<html><body style='width: 280px'>";
  private static final String END = "</body></html>";
  private static final String SERVER = "Our server sees your <b>IP</b>. RuneLite doesn’t run or verify it.";

  private SharingNotice() {}

  static String acceptanceKey(boolean live) {
    // Neither the old replay-only agreement nor the local test can enable forwarding.
    return live ? "replayAndHcwNotices120Accepted" : "localRecording120Accepted";
  }

  static String[] choices(boolean initial, boolean live) {
    String action = live ? "Accept sharing" : "Enable local test";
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

  // Use the entire dialog width, including the space below the information icon.
  static final class Prompt {
    final JOptionPane pane;
    final JButton accept, cancel;
    final JPanel footer = new JPanel(new GridLayout(1, 0, 8, 0));

    Prompt(boolean initial, boolean live) {
      this(content(initial, live), choices(initial, live), Style.SHARE, JOptionPane.INFORMATION_MESSAGE);
    }

    static Prompt withHighlights(boolean askToShare) {
      ReleaseHighlights news = new ReleaseHighlights();
      if (!askToShare) return new Prompt(new Object[]{news}, new String[]{"Got it"},
          Style.SHARE, JOptionPane.PLAIN_MESSAGE);
      news.setBorder(BorderFactory.createEmptyBorder(0, 0, 12, 0));
      return new Prompt(content(true, true, news), choices(true, true), Style.SHARE, JOptionPane.PLAIN_MESSAGE);
    }

    static Prompt viewerOnly() {
      return new Prompt(new Object[]{INTRO
          + "<b>Watch replays without automatic uploads.</b><br>"
          + "Your deaths and PKs stay on this device unless you choose Share. "
          + "No HCW announcements are forwarded.<br><br>" + SERVER + END},
          new String[]{"Viewer only", "Cancel"}, Style.VIEWER, JOptionPane.INFORMATION_MESSAGE);
    }

    private Prompt(Object[] message, String[] options, Style style, int type) {
      pane = new JOptionPane(message, type,
          JOptionPane.DEFAULT_OPTION, null, new Object[0], null);
      accept = action(options[0], style, true);
      accept.setDefaultCapable(false);
      accept.addActionListener(event -> pane.setValue(JOptionPane.OK_OPTION));
      footer.setBorder(BorderFactory.createEmptyBorder(0, 12, 12, 12));
      footer.add(accept);
      cancel = options.length == 1 ? null : action(options[1], Style.CANCEL, true);
      if (cancel != null) {
        cancel.addActionListener(event -> pane.setValue(JOptionPane.CANCEL_OPTION));
        footer.add(cancel);
      }
    }

    boolean show(Component owner, String title) {
      JDialog dialog = pane.createDialog(owner, title);
      try {
        dialog.getContentPane().add(footer, java.awt.BorderLayout.SOUTH);
        dialog.getRootPane().setDefaultButton(cancel);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return Integer.valueOf(JOptionPane.OK_OPTION).equals(pane.getValue());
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
        ? "<b>Auto-share ONLY</b> your hardcore deaths and HCW kills.<br>"
            + "Up to 14s of game data, no video. Public up to <b>7 days</b>.<br>"
            + "May show stats, gear, inventory and bank estimate.<br><br>"
            + "We relay <b>public HCW death notices</b>. No other chat.<br>"
            + "Both may show names and locations.<br>"
            + SERVER
        : "<b>Local test</b> saves replays on this device. Nothing is uploaded. This does not enable live sharing.";
    if (initial && live) {
      summary += "<br><br><b>Viewer only?</b> Close this and open <b>Recent Deaths</b>."
          + "<br><i>But since you never die, this doesn’t matter… Right?</i>";
    }

    JLabel more = new JLabel(INTRO + "<b>When</b> · Losing HCW or HCIM status, a confirmed HCGIM life loss "
        + "or an announced HCW PK. Up to 10 seconds before and 4 after.<br><br>"
        + "<b>Replay data</b> · Player names and combat levels, skills, total level, game mode, items and "
        + "quantities, including ground items. Auto-sharing requests boss KC and rank once. "
        + "Our server also sees a random session ID.<br><br>"
        + "<b>HCW broadcasts</b> · Selected sharing clients relay the game's public death lines, "
        + "including other players' names, total levels, killers, damage and regions. "
        + "Viewers on regular worlds can opt in. No private, friends or clan chat.<br><br>"
        + "<b>Storage</b> · Downloads stay for up to 7 days. Your deaths and favorites stay until unstarred. "
        + "Other viewers can keep copies.<br><br>"
        + "<b>Viewer only NEVER</b> forwards announcements or uploads automatically. It saves your PKs locally too. "
        + "You can confirm a one-time share without your bank estimate. "
        + "Switch modes in Settings &gt; Recording &amp; sharing." + END);
    more.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
    more.setVisible(false);

    JPanel links = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
    links.setOpaque(false);
    links.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
    if (live) {
      JToggleButton expand = new JToggleButton("What's shared?");
      expand.addActionListener(event -> {
        boolean open = expand.isSelected();
        if (news != null) news.setVisible(!open);
        more.setVisible(open);
        expand.setText(open ? "Hide details" : "What's shared?");
        // The option pane caches its message size. Recalculate before packing the dialog.
        for (Container parent = more.getParent(); parent != null && !(parent instanceof Window);
            parent = parent.getParent()) parent.invalidate();
        Window window = SwingUtilities.getWindowAncestor(links);
        if (window instanceof JDialog) {
          window.pack();
          window.setLocationRelativeTo(window.getOwner());
        }
      });
      links.add(expand);
      links.add(javax.swing.Box.createHorizontalStrut(6));
    }
    JButton learn = new JButton("Learn how it works");
    learn.addActionListener(event -> LinkBrowser.browse(GUIDE));
    links.add(learn);
    String notice = INTRO + summary + END;
    return news == null ? new Object[]{notice, links, more} : new Object[]{news, notice, links, more};
  }
}
