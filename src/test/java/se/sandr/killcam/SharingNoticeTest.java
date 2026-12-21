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
  @Test public void wideButtonNeedsADeliberateClickAndClosingIsNotConsent() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      SharingNotice.Prompt prompt=new SharingNotice.Prompt(true, true);
      assertFalse(prompt.accept.isDefaultCapable());
      assertNull(prompt.cancel);
      assertEquals("Accept sharing",prompt.accept.getText());
      assertEquals(0,prompt.pane.getOptions().length);
      assertSame(JOptionPane.UNINITIALIZED_VALUE,prompt.pane.getValue());
      prompt.footer.setSize(436,prompt.footer.getPreferredSize().height);
      prompt.footer.doLayout();
      assertEquals(436-24,prompt.accept.getWidth());
      assertTrue(prompt.accept.getHeight()>=32);
      assertTrue(prompt.accept.getFont().getSize()>=16);
      prompt.pane.setValue(JOptionPane.CLOSED_OPTION);
      assertNotEquals(JOptionPane.OK_OPTION,prompt.pane.getValue());
      var another=new SharingNotice.Prompt(true, true);
      another.accept.doClick(0);
      assertEquals(JOptionPane.OK_OPTION,another.pane.getValue());
      assertEquals("Enable local test",new SharingNotice.Prompt(true, false).accept.getText());
    });
  }

  @Test public void followUpHasTwoEqualButtonsAndCancelNeverEnablesSharing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      for (boolean live : new boolean[]{true, false}) {
        var prompt = new SharingNotice.Prompt(false, live);
        prompt.footer.setSize(436, prompt.footer.getPreferredSize().height);
        prompt.footer.doLayout();
        assertEquals(202, prompt.accept.getWidth());
        assertEquals(prompt.accept.getSize(), prompt.cancel.getSize());
        assertFalse(prompt.accept.isDefaultCapable());
        assertNotEquals(prompt.accept.getBackground(), prompt.cancel.getBackground());
        assertEquals(live ? "Accept sharing" : "Enable local test", prompt.accept.getText());
        prompt.cancel.doClick(0);
        assertEquals(JOptionPane.CANCEL_OPTION, prompt.pane.getValue());
      }
    });
  }

  @Test public void initialChoiceIsCompactAndDetailsDoNotAcceptSharing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      Object[] content = SharingNotice.content(true, true);
      String text = (String) content[0];
      assertTrue(text.replaceAll("<[^>]+>", " ").trim().split("\\s+").length <= 82);
      for (String phrase : new String[]{"ONLY","14s","7 days","bank estimate","IP","no video",
          "Prefer Viewer only?", "Recent Deaths", "Recording &amp; sharing"})
        assertTrue(phrase, text.contains(phrase));
      assertFalse(text.contains("HCW source"));
      JPanel controls = (JPanel) content[1];
      JToggleButton toggle = (JToggleButton) controls.getComponent(0);
      JLabel details = (JLabel) content[2];
      assertEquals("Learn how it works", ((JButton) controls.getComponent(2)).getText());
      String[] choices = SharingNotice.choices(true, true);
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

  @Test public void publicForwardingIsVisibleBeforeExpansionAndDevConsentIsSeparate() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertArrayEquals(new String[]{"Accept sharing", "Cancel"}, SharingNotice.choices(false,true));
      for (boolean first : new boolean[]{true,false}) {
        String text = (String) SharingNotice.content(first,true)[0];
        assertTrue(text.contains("public death announcements"));
        assertTrue(text.contains("names, damage and location"));
        assertTrue(text.contains("No other chat"));
        assertTrue(text.contains("Viewer only"));
      }
      Object[] local = SharingNotice.content(true,false);
      assertTrue(local[0].toString().contains("Nothing is uploaded"));
      assertEquals(1, ((JPanel) local[1]).getComponentCount());
      assertArrayEquals(new String[]{"Enable local test","Cancel"},SharingNotice.choices(false,false));
      assertNotEquals("replaySharing120Accepted",SharingNotice.acceptanceKey(true));
      assertNotEquals(SharingNotice.acceptanceKey(false),SharingNotice.acceptanceKey(true));
    });
  }
}
