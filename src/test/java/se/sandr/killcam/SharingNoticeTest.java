package se.sandr.killcam;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import org.junit.Test;
import static org.junit.Assert.*;

public class SharingNoticeTest {
  @Test public void initialChoiceIsCompactAndDetailsDoNotAcceptSharing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      Object[] content = SharingNotice.content(true, true, false);
      String text = (String) content[0];
      assertTrue(text.replaceAll("<[^>]+>", " ").trim().split("\\s+").length <= 72);
      for (String phrase : new String[]{"ONLY","14s","7 days","bank estimate","IP","No video",
          "Prefer Viewer only?", "Switch anytime", "Recording &amp; sharing"})
        assertTrue(phrase, text.contains(phrase));
      assertFalse(text.contains("HCW source"));
      JPanel controls = (JPanel) content[1];
      JToggleButton toggle = (JToggleButton) controls.getComponent(0);
      JLabel details = (JLabel) content[2];
      assertEquals("Learn how it works", ((JButton) controls.getComponent(2)).getText());
      String[] choices = SharingNotice.choices(true);
      assertArrayEquals(new String[]{"Accept sharing"}, choices);
      JOptionPane pane = new JOptionPane(content, JOptionPane.INFORMATION_MESSAGE,
          JOptionPane.DEFAULT_OPTION,null,choices,null);
      assertFalse(details.isVisible());
      int height = pane.getPreferredSize().height;
      toggle.doClick(0);
      assertTrue(details.isVisible());
      assertTrue(pane.getPreferredSize().height > height);
      for (String phrase : new String[]{"HCGIM","ground items","quantities","until unstarred","rank","session ID",
          "Viewer only NEVER"})
        assertTrue(phrase, details.getText().contains(phrase));
      toggle.doClick(0);
      assertFalse(details.isVisible());
      assertEquals(height, pane.getPreferredSize().height);
      assertSame(JOptionPane.UNINITIALIZED_VALUE,pane.getValue());
    });
  }

  @Test public void privateSourceDisclosureIsVisibleBeforeExpansion() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertArrayEquals(new String[]{"Accept sharing", "Cancel"}, SharingNotice.choices(false));
      for (boolean first : new boolean[]{true,false}) {
        String text = (String) SharingNotice.content(first,true,true)[0];
        assertTrue(text.contains("public HCW death"));
        assertTrue(text.contains("names, damage and location"));
        assertEquals(first,text.contains("Viewer only"));
      }
      Object[] local = SharingNotice.content(true,false,false);
      assertTrue(local[0].toString().contains("Nothing is uploaded"));
      assertEquals(1, ((JPanel) local[1]).getComponentCount());
    });
  }
}
