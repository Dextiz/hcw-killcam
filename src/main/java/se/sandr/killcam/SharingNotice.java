package se.sandr.killcam;

import java.awt.Container;
import java.awt.FlowLayout;
import java.awt.Window;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import net.runelite.client.util.LinkBrowser;

/** No consent changes until the parent dialog's explicit action is chosen. */
final class SharingNotice {
  private static final String GUIDE = "https://github.com/Dextiz/hcw-killcam#how-it-works";
  private static final String INTRO = "<html><body style='width: 280px'>";
  private static final String END = "</body></html>";

  private SharingNotice() {}

  static String[] choices(boolean initial) {
    return initial ? new String[]{"Accept sharing"} : new String[]{"Accept sharing", "Cancel"};
  }

  static Object[] content(boolean initial, boolean live, boolean source) {
    String viewer = initial
        ? "<b>Prefer Viewer only?</b> Switch anytime in<br><b>Settings &gt; Recording &amp; sharing</b>.<br>"
        : "You can turn sharing off anytime in settings.<br>";
    String operator = source ? "<br><br><b>HCW source:</b> Accepting also forwards public HCW death "
        + "announcements with names, damage and location. No other chat is forwarded." : "";
    String summary = live
        ? "<b>Auto-share</b> up to 14s of game events. No video.<br>"
            + "<b>ONLY</b> if you lose a hardcore life or get an HCW kill.<br><br>"
            + "Replays are public for up to <b>7 days</b> and may show your name, location, stats, gear, "
            + "inventory and bank estimate.<br><br>"
            + viewer + "Our server sees your IP." + operator
        : "<b>Local test</b> saves replays on this device. Nothing is uploaded. Your choice here "
            + "does not authorize live sharing.";
    summary += "<br><br><i>But since you never die, this doesn’t matter… Right?</i>";

    JLabel more = new JLabel(INTRO + "<b>When</b> · Losing HCW or HCIM status, a confirmed HCGIM life loss "
        + "or an announced HCW PK. Up to 10 seconds before and 4 after.<br><br>"
        + "<b>Replay data</b> · Player names and combat levels, skills, total level, game mode, items and "
        + "quantities, including ground items. Auto-sharing requests boss KC and rank once. "
        + "Our server also sees a random session ID.<br><br>"
        + "<b>Storage</b> · Downloads stay for up to 7 days. Your deaths and favorites stay until unstarred. "
        + "Other viewers can keep copies.<br><br>"
        + "<b>Viewer only NEVER</b> uploads automatically. It saves your PKs locally too. "
        + "You can confirm a one-time share without your bank estimate." + END);
    more.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
    more.setVisible(false);

    JPanel links = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
    links.setOpaque(false);
    links.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
    if (live) {
      JToggleButton expand = new JToggleButton("What's shared?");
      expand.addActionListener(event -> {
        boolean open = expand.isSelected();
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
    return new Object[]{INTRO + summary + END, links, more};
  }
}
