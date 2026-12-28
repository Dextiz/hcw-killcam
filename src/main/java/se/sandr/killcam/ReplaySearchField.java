package se.sandr.killcam;

import java.awt.*;
import java.awt.event.ActionEvent;
import java.util.function.Consumer;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.components.IconTextField;
import net.runelite.client.util.ImageUtil;

final class ReplaySearchField extends JPanel {
  private static final String HINT = "Search by player name";
  private static final ImageIcon ICON = new ImageIcon(ImageUtil.loadImageResource(IconTextField.class,
      IconTextField.Icon.SEARCH.getFile()));
  private final JTextField field = new JTextField(1) {
    @Override protected void paintComponent(Graphics graphics) {
      super.paintComponent(graphics);
      ICON.paintIcon(this, graphics, 7, (getHeight() - ICON.getIconHeight()) / 2);
      if (getDocument().getLength() != 0) return;
      graphics.setColor(Color.LIGHT_GRAY);
      graphics.drawString(HINT, getInsets().left + 1, getBaseline(getWidth(), getHeight()));
    }
  };

  ReplaySearchField(Consumer<String> search) {
    super(new BorderLayout());
    setBackground(ColorScheme.DARKER_GRAY_COLOR);
    field.setBackground(getBackground());
    field.setForeground(Color.WHITE);
    field.setCaretColor(Color.WHITE);
    field.setBorder(BorderFactory.createEmptyBorder(5, 13 + ICON.getIconWidth(), 5, 4));
    field.getAccessibleContext().setAccessibleName(HINT);
    field.setToolTipText("Find deaths by player name. Esc clears the search.");
    add(field, BorderLayout.CENTER);
    Action reset = new AbstractAction("×") {
      @Override public void actionPerformed(ActionEvent event) {
        field.setText("");
        field.requestFocusInWindow();
      }
    };
    JButton clear = new JButton(reset);
    clear.getAccessibleContext().setAccessibleName("Clear search");
    clear.setToolTipText("Clear search (Esc)");
    clear.setBorder(BorderFactory.createEmptyBorder(0, 7, 0, 7));
    clear.setContentAreaFilled(false);
    clear.setForeground(Color.LIGHT_GRAY);
    clear.setVisible(false);
    add(clear, BorderLayout.EAST);
    field.getInputMap().put(KeyStroke.getKeyStroke("ESCAPE"), "clear");
    field.getActionMap().put("clear", reset);
    field.getDocument().addDocumentListener(new DocumentListener() {
      @Override public void changedUpdate(DocumentEvent e) {}
      @Override public void insertUpdate(DocumentEvent e) { changed(); }
      @Override public void removeUpdate(DocumentEvent e) { changed(); }

      private void changed() {
        String text = field.getText();
        clear.setVisible(!text.isEmpty());
        search.accept(RecentDeaths.playerKey(text));
      }
    });
  }
}
