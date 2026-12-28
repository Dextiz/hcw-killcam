package se.sandr.killcam;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import net.runelite.client.config.ConfigItem;
import org.junit.Test;
import static se.sandr.killcam.KillCamRuntime.ReplayMode.*;
import static org.junit.Assert.*;

public class SharingNoticeTest {
  @Test public void oldConsentCannotEnableRealViewOrPublication() {
    assertEquals(LOCAL, KillCamRuntime.ReplayMode.restore(true, false, false));
    assertEquals(LOCAL, KillCamRuntime.ReplayMode.restore(false, false, true));
    assertEquals(VIEWER_ONLY, KillCamRuntime.ReplayMode.restore(true, true, true));
    assertEquals(SHARE, KillCamRuntime.ReplayMode.restore(true, false, true));
    assertTrue(SHARE.recordsRealView());
    assertFalse(VIEWER_ONLY.recordsRealView());
    assertFalse(LOCAL.recordsRealView());
  }

  @Test public void offlineTestCannotRestoreEarlierLiveConsentOnASharedProfile() {
    var profile = new java.util.HashMap<String, Boolean>();
    String live = SharingNotice.acceptanceKey(true);
    SharingNotice.recordChoice(true, true, profile::put);
    assertTrue(profile.get(live));
    SharingNotice.recordChoice(false, false, profile::put);
    assertFalse(profile.get(live));
    SharingNotice.recordChoice(false, true, profile::put);
    assertTrue(profile.get(SharingNotice.acceptanceKey(false)));
    assertFalse(profile.get(live));
    SharingNotice.recordChoice(true, true, profile::put);
    SharingNotice.recordChoice(true, false, profile::put);
    assertFalse(profile.get(live));
  }

  @Test public void updateForAnExistingUserIsInformationalOnly() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var news = SharingNotice.Prompt.withHighlights(false);
      Object[] content = (Object[]) news.pane.getMessage();
      assertEquals(1, content.length);
      assertTrue(content[0] instanceof ReleaseHighlights);
      assertNull(news.cancel);
      assertEquals("Got it", news.accept.getText());
      assertEquals(0, news.pane.getOptions().length);
      assertNotEquals(SharingNotice.acceptanceKey(true), ReleaseHighlights.SEEN_KEY);
      assertNotEquals(KillCamConfig.SHARING_KEY, ReleaseHighlights.SEEN_KEY);
      assertNotEquals(KillCamConfig.VIEWER_ONLY_KEY, ReleaseHighlights.SEEN_KEY);
      assertEquals(3, imageCount((ReleaseHighlights) content[0]));
    });
  }

  private static int imageCount(java.awt.Container root) {
    int total = 0;
    for (var child : root.getComponents()) {
      if (child instanceof JLabel && ((JLabel) child).getIcon() != null) total++;
      else if (child instanceof java.awt.Container) total += imageCount((java.awt.Container) child);
    }
    return total;
  }

  @Test public void updateAndFirstConsentShareOneWindowAndDetailsFit() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var first = SharingNotice.Prompt.withHighlights(true);
      Object[] content = (Object[]) first.pane.getMessage();
      var news = (ReleaseHighlights) content[0];
      assertEquals(SharingNotice.content(true, true)[0], content[1]);
      assertEquals("Accept sharing and start viewing", first.accept.getText());
      assertFalse(first.accept.isDefaultCapable());
      assertNull(first.cancel);
      var details = (JToggleButton) ((JPanel) content[2]).getComponent(0);
      var disclosure = (JScrollPane) content[3];
      assertTrue(news.isVisible());
      assertFalse(disclosure.isVisible());
      details.doClick(0);
      assertFalse(news.isVisible());
      assertTrue(disclosure.isVisible());
      details.doClick(0);
      assertTrue(news.isVisible());
      assertFalse(disclosure.isVisible());
      assertSame(JOptionPane.UNINITIALIZED_VALUE, first.pane.getValue());
      first.pane.setValue(JOptionPane.CLOSED_OPTION);
      assertNotEquals(JOptionPane.OK_OPTION, first.pane.getValue());
    });
  }

  @Test public void settingsLeaveConfirmationToThePlugin() throws Exception {
    for (String method : new String[]{"shareDeathReplays", "viewerOnly"}) {
      ConfigItem item = KillCamConfig.class.getMethod(method).getAnnotation(ConfigItem.class);
      assertTrue("RuneLite would add a second dialog for " + method, item.warning().isEmpty());
    }
    assertTrue(SHARE.needsConfirmationFrom(LOCAL, true));
    assertTrue(SHARE.needsConfirmationFrom(VIEWER_ONLY, true));
    assertTrue(VIEWER_ONLY.needsConfirmationFrom(LOCAL, true));
    assertFalse(VIEWER_ONLY.needsConfirmationFrom(SHARE, true));
    assertFalse(VIEWER_ONLY.needsConfirmationFrom(LOCAL, false));
    for (KillCamRuntime.ReplayMode mode : KillCamRuntime.ReplayMode.values()) {
      assertFalse(LOCAL.needsConfirmationFrom(mode, true));
      assertFalse(mode.needsConfirmationFrom(mode, true));
    }
  }

  @Test public void viewerConfirmationDoesNotOfferSharing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var prompt = SharingNotice.Prompt.viewerOnly();
      String notice = (String) ((Object[]) prompt.pane.getMessage())[0];
      assertTrue(notice.contains("without automatic uploads"));
      assertTrue(notice.contains("3D"));
      assertTrue(notice.contains("cursor"));
      assertTrue(notice.contains("IP"));
      assertTrue(notice.contains("RuneLite"));
      assertEquals("Viewer only", prompt.accept.getText());
      assertEquals(SharingNotice.Style.VIEWER.background, prompt.accept.getBackground());
      assertFalse(prompt.accept.isDefaultCapable());
      assertEquals("Cancel", prompt.cancel.getText());
      prompt.cancel.doClick(0);
      assertEquals(JOptionPane.CANCEL_OPTION, prompt.pane.getValue());
      var confirmed = SharingNotice.Prompt.viewerOnly();
      confirmed.accept.doClick(0);
      assertEquals(JOptionPane.OK_OPTION, confirmed.pane.getValue());
    });
  }

  @Test public void wideButtonNeedsADeliberateClickAndClosingIsNotConsent() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      SharingNotice.Prompt prompt=new SharingNotice.Prompt(true, true);
      assertFalse(prompt.accept.isDefaultCapable());
      assertNull(prompt.cancel);
      assertEquals("Accept sharing and start viewing",prompt.accept.getText());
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
        assertEquals(16, prompt.accept.getFont().getSize());
        assertEquals(16, prompt.cancel.getFont().getSize());
        assertTrue(prompt.accept.getFont().isBold());
        assertTrue(prompt.cancel.getFont().isBold());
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
      assertNotEquals("realViewAndHcwNotices200Accepted", SharingNotice.acceptanceKey(true));
      Object[] content = SharingNotice.content(true, true);
      String text = (String) content[0];
      assertTrue(text.replaceAll("<[^>]+>", " ").trim().split("\\s+").length <= 84);
      for (String phrase : new String[]{"ONLY","14s","7 days","bank estimate","IP","no video",
          "Viewer only?", "Recent Deaths", "never die", "Real View", "cursor", "clicks", "camera", "HUD", "Split Screen"})
        assertTrue(phrase, text.contains(phrase));
      assertFalse(text.contains("HCW source"));
      JPanel controls = (JPanel) content[1];
      JToggleButton toggle = (JToggleButton) controls.getComponent(0);
      JScrollPane details = (JScrollPane) content[2];
      assertEquals("Learn how it works", ((JButton) controls.getComponent(2)).getText());
      String[] choices = SharingNotice.choices(true, true);
      assertArrayEquals(new String[]{"Accept sharing and start viewing"}, choices);
      JOptionPane pane = new JOptionPane(content, JOptionPane.INFORMATION_MESSAGE,
          JOptionPane.DEFAULT_OPTION,null,choices,null);
      assertFalse(details.isVisible());
      int height = pane.getPreferredSize().height;
      toggle.doClick(0);
      assertTrue(details.isVisible());
      assertTrue(pane.getPreferredSize().height > height);
      assertTrue("Expanded prompt fits small screens",pane.getPreferredSize().height < 680);
      for (String phrase : new String[]{"HCGIM","names of other combat participants","ground items","quantities","until unstarred","rank","session ID",
          "Viewer only NEVER", "damage", "Recording &amp; sharing", "sound", "keystrokes",
          "If both players share", "PK Cam", "Death Cam", "Split Screen",
          "59 × 59", "9 × 9", "all four planes", "heights", "bridges"})
        assertTrue(phrase, ((JLabel) details.getViewport().getView()).getText().contains(phrase));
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
        assertTrue(text.contains("public HCW death notices"));
        assertTrue(text.contains("names and locations"));
        assertTrue(text.contains("Split Screen"));
        assertTrue(text.contains("No other chat"));
        assertTrue(text.contains("IP"));
        assertTrue(text.contains("RuneLite"));
        if (!first) assertTrue(text.replaceAll("<[^>]+>", " ").trim().split("\\s+").length <= 70);
      }
      Object[] local = SharingNotice.content(true,false);
      assertTrue(local[0].toString().contains("Nothing is uploaded"));
      assertEquals(1, ((JPanel) local[1]).getComponentCount());
      assertArrayEquals(new String[]{"Enable local test","Cancel"},SharingNotice.choices(false,false));
      assertNotEquals("replaySharing120Accepted",SharingNotice.acceptanceKey(true));
      assertNotEquals("replayAndHcwNotices120Accepted",SharingNotice.acceptanceKey(true));
      assertNotEquals("releaseNotes12Seen",ReleaseHighlights.SEEN_KEY);
      assertNotEquals(SharingNotice.acceptanceKey(false),SharingNotice.acceptanceKey(true));
    });
  }
}
