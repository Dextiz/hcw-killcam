package se.sandr.killcam;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Color;
import java.util.List;
import javax.swing.*;
import se.sandr.killcam.RecentDeaths.Delivery;

import static java.awt.BorderLayout.*;

final class DevHistory {
  // Dev builds have no relay. Keep examples separate from history, favorites and the upload queue.
  static void addUploadPreview(ReplayHistoryPanel history, Runnable playDemo) {
    JToggleButton toggle = new JToggleButton("Upload preview · 1.2 dev", true);
    toggle.setMaximumSize(new Dimension(Integer.MAX_VALUE, toggle.getPreferredSize().height));
    toggle.setAlignmentX(Component.CENTER_ALIGNMENT);
    JPanel examples = ReplayHistoryPanel.column();
    examples.add(ReplayHistoryPanel.hint("Simulated · nothing is sent", Color.LIGHT_GRAY));
    long at = System.currentTimeMillis();
    for (Delivery state : List.of(Delivery.PRIVATE, Delivery.FAILED, Delivery.SENT, Delivery.SENDING, Delivery.LOCAL)) {
      var row = history.new ReplayRow(true);
      row.showTitle("HCW Demo", playDemo);
      row.starButton.setVisible(false);
      row.showDelivery(at, state);
      if (state == Delivery.FAILED) {
        row.allowRetry(() -> {
          row.uploadButton.setVisible(false);
          row.showDelivery(at, Delivery.SENDING);
          Timer done = new Timer(1500, event -> row.showDelivery(at, Delivery.SENT));
          done.setRepeats(false);
          done.start();
        });
        row.uploadButton.setToolTipText("Simulate a successful retry locally");
      }
      examples.add(row);
    }
    toggle.addActionListener(event -> examples.setVisible(toggle.isSelected()));
    history.preview.add(toggle, NORTH);
    history.preview.add(examples, CENTER);
  }
}
