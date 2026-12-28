package se.sandr.killcam;

import static org.junit.Assert.*;

import java.awt.Component;
import java.awt.Container;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.*;
import net.runelite.client.util.Filepath;
import okhttp3.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReplayHistoryRefreshTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();

  private ReplayHistoryPanel panel;

  static JTextField search(Container parent) {
    for (Component child : parent.getComponents()) {
      if (child instanceof JTextField) return (JTextField) child;
      if (child instanceof Container) {
        var field = search((Container) child);
        if (field != null) return field;
      }
    }
    return null;
  }

  @Test public void searchFindsSavedDeathsBeyondTheFirstPageAndClearsWithEscape() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var clicked = new AtomicReference<FavoriteReplays.Entry>();
    try (var engine = new ReplayEngine(new Listener())) {
      SwingUtilities.invokeAndWait(() -> {
        panel = new ReplayHistoryPanel(engine, null, new DownloadedReplays(() -> root, System::currentTimeMillis),
            null, d -> {}, clicked::set, demo -> {}, () -> false, b -> {});
        try {
          long now = System.currentTimeMillis();
          var target = new FavoriteReplays.Entry(new java.util.UUID(0, 98), now, "Iron Bird", true);
          panel.ownDeathSaved(target);
          panel.viewed(target.id);
          for (int i = 1; i <= 42; i++)
            panel.ownDeathSaved(new FavoriteReplays.Entry(new java.util.UUID(0, i), now, "Local " + i, false));
          assertNull(find(panel, "Iron Bird · PK"));
          assertNotNull(find(panel, "Show more"));
          JTextField field = search(panel);
          assertNotNull("Missing death search", field);
          field.setText("  ON_bI  ");
          var result = find(panel, "Iron Bird · PK");
          assertNotNull(result);
          assertNull(find(panel, "Show more"));
          assertNull(find(panel, "Demo CG"));
          assertNull(find(panel, "Local 42"));
          assertNull(clicked.get());
          ((AbstractButton) find(result.getParent().getParent(), "Replay")).doClick(0);
          assertSame(target, clicked.get());
          field.setText("iron\u00a0bird");
          assertNotNull(find(panel, "Iron Bird · PK"));
          field.setText("Nothing");
          assertNotNull(find(panel, "No matching deaths"));
          field.setText("doom");
          assertNotNull(find(panel, "Demo Doom"));
          assertNull(find(panel, "Demo Entrana"));
          field.setText("entrana");
          assertNull(find(panel, "Demo Doom"));
          assertNotNull(find(panel, "Demo Entrana"));
          field.setText("demo");
          ((AbstractButton) find(panel, "Hide demos")).doClick(0);
          assertNull(find(panel, "Demo Doom"));
          assertNull(find(panel, "Demo Entrana"));
          assertNotNull(find(panel, "No matching deaths"));
          Object clear = field.getInputMap().get(KeyStroke.getKeyStroke("ESCAPE"));
          field.getActionMap().get(clear).actionPerformed(null);
          assertEquals("", field.getText());
          assertNotNull(find(panel, "Show more"));
          assertNotNull(find(panel, "Local 42"));
          assertNull(find(panel, "Demo CG"));
        } finally { panel.close(); }
      });
    }
  }

  private static String page(int from, String player) {
    var result = new StringBuilder();
    long at = System.currentTimeMillis();
    for (int i = 0; i < ReplayArchiveClient.PAGE_SIZE; i++)
      result.append(row(from - i, at - i, player + (from - i)));
    return result.toString();
  }

  private void press(String label) {
    AbstractButton button = (AbstractButton) find(panel, label);
    assertNotNull(label, button);
    assertTrue(label, button.isEnabled());
    button.doClick(0);
  }

  @Test public void previousAndNextReuseCachedPagesAndStopAtBothEnds() throws Exception {
    withHistory(() -> {
      await("Bird120");
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(find(panel, "Refresh"));
        assertNotNull(find(panel, "Prev page"));
        assertFalse(find(panel, "Prev page").isEnabled());
        press("Next page");
      });
      await("Bird80");
      SwingUtilities.invokeAndWait(() -> {
        press("Prev page");
        assertNotNull(find(panel, "Bird120"));
        assertNull(find(panel, "Bird80"));
        press("Next page");
        assertNotNull(find(panel, "Bird80"));
        press("Next page");
      });
      await("Bird40");
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(find(panel, "Next page").isEnabled());
        var field = search(panel);
        field.setText("bird");
        assertFalse(find(panel, "Prev page").isEnabled());
        press("Next page");
        assertNull(find(panel, "Bird120"));
        assertNotNull(find(panel, "Bird80"));
        press("Prev page");
        assertNotNull(find(panel, "Bird120"));
        field.setText("");
        assertNotNull(find(panel, "Bird40"));
        press("Prev page");
        press("Prev page");
        assertFalse(find(panel, "Prev page").isEnabled());
      });
    }, page(120, "Bird"), page(80, "Bird"), row(40, System.currentTimeMillis(), "Bird40"));
  }

  @Test public void localPagingResumesAfterSearchAndDisablesOnLastPage() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    try (var engine = new ReplayEngine(new Listener())) {
      SwingUtilities.invokeAndWait(() -> {
        panel = new ReplayHistoryPanel(engine, null, new DownloadedReplays(() -> root, System::currentTimeMillis),
            null, d -> {}, e -> {}, demo -> {}, () -> true, b -> {});
        try {
          long now = System.currentTimeMillis();
          for (int i = 1; i <= 43; i++)
            panel.ownDeathSaved(new FavoriteReplays.Entry(new java.util.UUID(0, i), now, "Local " + i, false));
          assertNotNull(find(panel, "Local 43"));
          press("Next page");
          assertNull(find(panel, "Local 43"));
          assertNotNull(find(panel, "Local 1"));
          assertFalse(find(panel, "Next page").isEnabled());
          search(panel).setText("Local 43");
          assertNotNull(find(panel, "Local 43"));
          search(panel).setText("");
          assertNotNull(find(panel, "Local 1"));
          press("Prev page");
          assertFalse(find(panel, "Prev page").isEnabled());
          assertNotNull(find(panel, "Local 43"));
        } finally { panel.close(); }
      });
    }
  }

  @Test public void previousAfterFailedNextCancelsTheRetryAndPreservesBothCachedPages() throws Exception {
    withHistory(() -> {
      await("Bird120");
      SwingUtilities.invokeAndWait(() -> press("Next page"));
      await("Bird80");
      SwingUtilities.invokeAndWait(() -> press("Next page"));
      await("Retrying history...");
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(find(panel, "Bird80"));
        press("Prev page");
        assertNotNull(find(panel, "Bird120"));
        assertNull(find(panel, "Retrying history..."));
      });
      Thread.sleep(1750);
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(find(panel, "Bird120"));
        press("Next page");
        assertNotNull(find(panel, "Bird80"));
      });
    }, page(120, "Bird"), page(80, "Bird"), "502");
  }

  @Test public void pairedPreviewIsPlayableInRecentDeathsWithoutShowingUnrelatedLocalDeaths() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var favorites = new FavoriteReplays(() -> root);
    var clicked = new AtomicReference<RecentDeaths.Death>();
    var pair = new DevPair(folder.getRoot().toPath(), false, "HCW Demo", "Tester");
    try (var engine = new ReplayEngine(new Listener() {
      @Override public void historyChanged() {
        SwingUtilities.invokeLater(() -> { if (panel != null) panel.localChanged(); });
      }
    }, true, KillCamRuntime::now, pair)) {
      engine.setRelayMode(null, null, false, favorites);
      engine.setClientRevision(243);
      engine.localPlayerName("Tester");
      SwingUtilities.invokeAndWait(() -> {
        panel = new ReplayHistoryPanel(engine, favorites, new DownloadedReplays(() -> root, System::currentTimeMillis),
            null, clicked::set, e -> {}, demo -> {}, () -> true, b -> {});
        panel.onActivate();
      });
      try {
        var clip = ReplayFixture.clip(243);
        var death = new RecentDeaths.Death(java.util.UUID.randomUUID(), clip,ReplayCodec.encodePrivate(clip),
            System.currentTimeMillis(), Long.MAX_VALUE, true);
        new DevPair(folder.getRoot().toPath(), true, "HCW Demo", "Tester").send(clip, death);
        await("HCW Demo");
        SwingUtilities.invokeAndWait(() -> {
          panel.ownDeathSaved(new FavoriteReplays.Entry(java.util.UUID.randomUUID(), System.currentTimeMillis(),
              "Private", false));
          assertNull(find(panel, "Private"));
          assertFalse(find(panel,"Prev page").isEnabled());
          assertFalse(find(panel,"Next page").isEnabled());
          press("Play");
          assertEquals(death.id, clicked.get().id);
          search(panel).setText("absent");
          assertNull(find(panel, "HCW Demo"));
          search(panel).setText("hcw");
          assertNotNull(find(panel, "HCW Demo"));
        });
      } finally { SwingUtilities.invokeAndWait(panel::close); }
    }
  }

  @Test public void searchReachesOlderPagesWithoutSendingTextOrFetchingClips() throws Exception {
    long now = System.currentTimeMillis();
    withHistory(() -> {
      await("First120");
      SwingUtilities.invokeAndWait(() -> {
        var field = search(panel);
        assertNotNull(field);
        field.setText("first");
        field.setText("no match");
        field.setText("Bi_rd");
        assertNull(find(panel, "First120"));
      });
      await("Big Bi Rd");
      SwingUtilities.invokeAndWait(() -> {
        var field = search(panel);
        field.setText("middle");
        assertNotNull(find(panel, "Middle80"));
        assertNull(find(panel, "Big Bi Rd"));
        field.setText("absent");
        assertNotNull(find(panel, "No matching deaths"));
        field.setText("  ");
        assertNotNull(find(panel, "First120"));
        assertNull(find(panel, "Middle80"));
        assertTrue(find(panel, "Next page").isEnabled());
      });
    }, page(120, "First"), page(80, "Middle"), row(40, now, "Big Bi Rd"));
  }

  @Test public void searchCanStartOnPageTwoAndKeepsThatPageWhenCleared() throws Exception {
    withHistory(() -> {
      await("Bird120");
      SwingUtilities.invokeAndWait(() -> ((AbstractButton) find(panel, "Next page")).doClick(0));
      await("Bird80");
      SwingUtilities.invokeAndWait(() -> {
        var field = search(panel);
        field.setText("bird");
        assertNotNull(find(panel, "Bird120"));
        assertNull(find(panel, "Bird80"));
        ((AbstractButton) find(panel, "Show more")).doClick(0);
        assertNotNull(find(panel, "Bird80"));
      });
      await("80+ matches");
      SwingUtilities.invokeAndWait(() -> {
        ((AbstractButton) find(panel, "Show more")).doClick(0);
        assertNotNull(find(panel, "Bird40"));
        assertNotNull(find(panel, "81 matches"));
        ((AbstractButton) find(panel, "×")).doClick(0);
        assertNull(find(panel, "Bird120"));
        assertNotNull(find(panel, "Bird80"));
        assertNull(find(panel, "Bird40"));
        ((AbstractButton) find(panel, "Next page")).doClick(0);
        assertNotNull(find(panel, "Bird40"));
      });
    }, page(120, "Bird"), page(80, "Bird"), row(40, System.currentTimeMillis(), "Bird40"));
  }

  @Test public void noFalseEmptyResultOnInterruptedSearchAndRetryUsesTheSamePage() throws Exception {
    withHistory(() -> {
      await("Bird80");
      SwingUtilities.invokeAndWait(() -> search(panel).setText("owl"));
      await("Search incomplete");
      SwingUtilities.invokeAndWait(() -> {
        assertNull(find(panel, "No matching deaths"));
        ((AbstractButton) find(panel, "Retry")).doClick(0);
      });
      await("Snow Owl");
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(find(panel, "1 match"));
        assertNull(find(panel, "Retry"));
        assertEquals("owl", search(panel).getText());
      });
    }, page(80, "Bird"), "502", row(40, System.currentTimeMillis(), "Snow Owl"));
  }

  @Test public void archiveSearchRespectsAudienceChangesAndIgnoresRepliesFromEarlierSearches() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var saved = new FavoriteReplays(() -> root);
    var requests = new AtomicInteger();
    long now = System.currentTimeMillis();
    var http = mockHistory(requests, new String[]{page(120, "Bird"), row(80, now, "Old Owl"),
        page(80, "Bird"), row(40, now, "New Owl") + row(39, now, "Hidden Owl")});
    var waiting = new CompletableFuture<Void>();
    var stale = new CompletableFuture<Boolean>();
    try (var engine = new ReplayEngine(new Listener())) {
      engine.setRelayMode(http, HttpUrl.get("https://relay.example.test/events"), false, saved);
      SwingUtilities.invokeAndWait(() -> {
        panel = new ReplayHistoryPanel(engine, saved, new DownloadedReplays(() -> root, System::currentTimeMillis),
            entry -> {
              if (entry.player.equals("Old Owl")) {
                waiting.complete(null);
                return stale;
              }
              return CompletableFuture.completedFuture(entry.id <= 40 && entry.id != 39 || entry.id > 80);
            }, d -> {}, f -> {}, demo -> {}, () -> true, b -> {});
        panel.onActivate();
      });
      try {
        await("Bird120");
        SwingUtilities.invokeAndWait(() -> search(panel).setText("owl"));
        waiting.get(5, TimeUnit.SECONDS);
        SwingUtilities.invokeAndWait(panel::filtersChanged);
        await("New Owl");
        stale.complete(true);
        SwingUtilities.invokeAndWait(() -> {
          assertEquals(4, requests.get());
          assertNull(find(panel, "Hidden Owl"));
          assertNull(find(panel, "Old Owl"));
          assertNotNull(find(panel, "New Owl"));
          search(panel).setText("Bird");
          assertNull(find(panel, "Bird120"));
          assertNotNull(find(panel, "No matching deaths"));
        });
      } finally { SwingUtilities.invokeAndWait(panel::close); }
    } finally {
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  private static void layoutAll(Container parent) {
    parent.doLayout();
    for (Component child : parent.getComponents())
      if (child.isVisible() && child instanceof Container) layoutAll((Container) child);
  }

  @Test public void widePkNamesCannotPushPlayOrTheStarOutOfTheViewport() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    try (var engine = new ReplayEngine(new Listener())) {
      SwingUtilities.invokeAndWait(() -> {
        var history = new ReplayHistoryPanel(engine, null, new DownloadedReplays(() -> root, System::currentTimeMillis),
            null, d -> {}, entry -> {}, demo -> {}, () -> true, b -> {});
        try {
          String name = "WWWWWWWWWWWW";
          for (int i = 0; i < 10; i++)
            history.ownDeathSaved(new FavoriteReplays.Entry(new java.util.UUID(0, i), System.currentTimeMillis(), name, true));
          var play = (JButton) find(history, "Play");
          var row = (ReplayHistoryPanel.ReplayRow) play.getParent().getParent();
          var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, row);
          for (int width : new int[]{242, 225, 210, 198, 320}) {
            history.setSize(width, 300);
            layoutAll(history);
            layoutAll(history);
            assertTrue(row.starButton.getWidth() > 0);
            assertTrue(SwingUtilities.convertRectangle(row.starButton.getParent(), row.starButton.getBounds(), viewport)
                .getMaxX() <= viewport.getWidth());
            assertTrue(play.getWidth() >= play.getPreferredSize().width);
            assertEquals("Play " + name + " · PK", play.getAccessibleContext().getAccessibleName());
          }
          history.setSize(225, 300);
          layoutAll(history);
          var box = play.getBounds();
          history.viewed(new java.util.UUID(0, 9));
          layoutAll(history);
          assertEquals("Replay", play.getText());
          assertEquals(box, play.getBounds());
        } finally { history.close(); }
      });
    }
  }

  @Test public void viewedFollowsClipIdsAcrossTabsRefreshAndRestartEvenWithIdenticalNames() throws Exception {
    long now = System.currentTimeMillis();
    String page = row(24, now, "Twin") + row(23, now - 1, "Twin");
    var id = new java.util.UUID(0, 24);
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var saved = new FavoriteReplays(() -> root);
    withHistory(() -> {
      await("Twin");
      SwingUtilities.invokeAndWait(() -> {
        var first = find(panel, "Twin").getParent().getParent();
        var gold = first.getBackground();
        assertTrue(gold.getRed() > gold.getBlue());
        var play = (JButton) find(first, "Play");
        assertEquals("Play Twin", play.getAccessibleContext().getAccessibleName());
        assertNull(find(panel, "Replay"));
        panel.viewed(id);
        assertSame(play, find(first, "Replay"));
        assertEquals(net.runelite.client.ui.ColorScheme.DARKER_GRAY_COLOR, first.getBackground());
        assertEquals("Replay Twin", play.getAccessibleContext().getAccessibleName());
        assertNotNull(find(panel, "Play"));
        ((AbstractButton) find(panel, "Local Deaths")).doClick(0);
        ((AbstractButton) find(panel, "Recent Deaths")).doClick(0);
        assertNotNull(find(panel, "Replay"));
      });
      await("Fresh");
      long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (saved.viewed().isEmpty() && System.nanoTime() < end) Thread.sleep(10);
      assertEquals(java.util.Set.of(id), saved.viewed());
    }, page, row(25, now + 1, "Fresh") + page);
    withHistory(() -> {
      await("Replay");
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(find(panel, "Play"));
        assertNotNull(find(find(panel, "Twin").getParent().getParent(), "Replay"));
      });
    }, page);
  }

  @Test public void aTransientFileFailureOnStartupOrPlaybackDoesNotLoseEitherViewedClip() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var saved = new FavoriteReplays(() -> root);
    var first = ReplayDemo.GAUNTLET.id();
    var second = ReplayDemo.DOOM.id();
    saved.markViewed(first);
    var unavailable = new java.util.concurrent.atomic.AtomicBoolean(true);
    var failures = new AtomicInteger();
    var interrupted = new FavoriteReplays(() -> {
      if (unavailable.getAndSet(false)) {
        failures.incrementAndGet();
        throw new java.io.IOException("Temporary outage");
      }
      return root;
    });
    try (var engine = new ReplayEngine(new Listener())) {
      SwingUtilities.invokeAndWait(() -> panel = new ReplayHistoryPanel(engine, interrupted,
          new DownloadedReplays(() -> root, System::currentTimeMillis),
          null, d -> {}, entry -> {}, demo -> {}, () -> false, b -> {}));
      try {
        await("Replay");
        SwingUtilities.invokeAndWait(() -> {
          var firstRow = find(panel, "Demo CG").getParent().getParent();
          var secondRow = find(panel, "Demo Doom").getParent().getParent();
          assertNotNull(find(firstRow, "Replay"));
          assertNotNull(find(secondRow, "Play"));
          unavailable.set(true);
          panel.viewed(second);
          assertNotNull(find(secondRow, "Replay"));
        });
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (saved.viewed().size() < 2 && System.nanoTime() < end) Thread.sleep(10);
        assertEquals(java.util.Set.of(first, second), saved.viewed());
        assertEquals(2, failures.get());
      } finally { SwingUtilities.invokeAndWait(panel::close); }
    }
  }

  @Test public void aPlayRequestAloneDoesNotMarkADemoOrFavoriteViewed() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var clicks = new AtomicInteger();
    try (var engine = new ReplayEngine(new Listener())) {
      SwingUtilities.invokeAndWait(() -> {
        var history = new ReplayHistoryPanel(engine, null, new DownloadedReplays(() -> root, System::currentTimeMillis),
            null, d -> {}, entry -> clicks.incrementAndGet(), demo -> clicks.incrementAndGet(), () -> false, b -> {});
        try {
          var id = java.util.UUID.randomUUID();
          history.ownDeathSaved(new FavoriteReplays.Entry(id, System.currentTimeMillis(), "First", false));
          for (String title : new String[]{"Demo CG", "First"}) {
            var row = find(history, title).getParent().getParent();
            var play = (JButton) find(row, "Play");
            play.doClick(0);
            assertSame(play, find(row, "Play"));
            history.viewed(title.equals("First") ? id : ReplayDemo.GAUNTLET.id());
            assertSame(play, find(row, "Replay"));
            play.doClick(0);
          }
          assertEquals(4, clicks.get());
          assertNotNull(find(history, "Play"));
        } finally { history.close(); }
      });
    }
  }

  @Test public void closingTheSidebarDrainsAViewWaitingForAnotherClient() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var other = new FavoriteReplays(() -> root);
    var one = ReplayDemo.GAUNTLET.id();
    var two = ReplayDemo.DOOM.id();
    other.markViewed(one);
    var marker = root.join("saved-replays", "viewed-v1.lock");
    marker.createDirectory();
    var writes = new java.util.concurrent.CountDownLatch(5);
    var local = new FavoriteReplays(() -> {
      writes.countDown();
      return root;
    });
    try (var engine = new ReplayEngine(new Listener())) {
      SwingUtilities.invokeAndWait(() -> {
        panel = new ReplayHistoryPanel(engine, local, new DownloadedReplays(() -> root, System::currentTimeMillis),
            null, d -> {}, entry -> {}, demo -> {}, () -> false, b -> {});
        panel.viewed(two);
        panel.close();
      });
      assertTrue(writes.await(3, TimeUnit.SECONDS));
      assertEquals(java.util.Set.of(one), other.viewed());
      marker.delete();
      long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (other.viewed().size() < 2 && System.nanoTime() < end) Thread.sleep(10);
      assertEquals(java.util.Set.of(one, two), other.viewed());
    }
  }

  @Test public void refreshKeepsExistingRowsAndDiscardsResponsesFromThePreviousTab() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var favorites = new FavoriteReplays(() -> root);
    long now = System.currentTimeMillis();
    String first = row(1, now, "First");
    String both = row(2, now, "Second") + first;
    String[] pages = {first, both, row(5, now, "Newest") + both, row(3, now, "Stale"), row(4, now, "Current"), null};
    var requests = new AtomicInteger();
    var http = mockHistory(requests, pages);
    var second = new CompletableFuture<Boolean>();
    var stale = new CompletableFuture<Boolean>();
    var filteringStale = new CompletableFuture<Void>();
    try (var engine = new ReplayEngine(new Listener())) {
      engine.setRelayMode(http, HttpUrl.get("https://relay.example.test/events"), false, favorites);
      SwingUtilities.invokeAndWait(() -> {
        panel = new ReplayHistoryPanel(engine, favorites, new DownloadedReplays(() -> root, System::currentTimeMillis),
            entry -> {
              if (entry.id == 2) return second;
              if (entry.id == 3) {
                filteringStale.complete(null);
                return stale;
              }
              return CompletableFuture.completedFuture(true);
            }, death -> {}, entry -> {}, demo -> {}, () -> true, hidden -> {});
        panel.onActivate();
      });
      try {
        Component original = await("First");
        var detached = new AtomicInteger();
        SwingUtilities.invokeAndWait(() -> {
          Container row = original.getParent().getParent();
          row.getParent().addContainerListener(new java.awt.event.ContainerAdapter() {
            @Override public void componentRemoved(java.awt.event.ContainerEvent e) {
              if (e.getChild() == row) detached.incrementAndGet();
            }
          });
          panel.refreshArchive();
          assertSame("Existing row vanished during refresh", original, find(panel, "First"));
          panel.refreshArchive();
          panel.refreshArchive();
        });
        second.complete(true);
        await("Newest");
        SwingUtilities.invokeAndWait(() -> {
          assertEquals(3, requests.get());
          assertSame("Existing row was rebuilt", original, find(panel, "First"));
          assertEquals("Unchanged row was detached", 0, detached.get());
          panel.refreshArchive();
        });
        filteringStale.get(5, TimeUnit.SECONDS);
        SwingUtilities.invokeAndWait(() -> {
          ((AbstractButton) find(panel, "Local Deaths")).doClick(0);
          assertNull(find(panel, "Second"));
          ((AbstractButton) find(panel, "Recent Deaths")).doClick(0);
        });
        Component current = await("Current");
        stale.complete(true);
        SwingUtilities.invokeAndWait(() -> {
          assertNull(find(panel, "Stale"));
          assertSame(current, find(panel, "Current"));
          panel.refreshArchive();
        });
        await("Retrying history...");
        SwingUtilities.invokeAndWait(() -> {
          assertSame(current, find(panel, "Current"));
          assertEquals(6, requests.get());
        });
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    } finally {
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  @Test public void failedReopenKeepsLastPageAndRecoversWithoutManualRefresh() throws Exception {
    long now = System.currentTimeMillis();
    String first = row(1, now, "First");
    String recovered = row(2, now, "New") + first;
    withHistory(() -> {
      await("First");
      SwingUtilities.invokeAndWait(() -> {
        ((AbstractButton) find(panel, "Local Deaths")).doClick(0);
        assertNull(find(panel, "First"));
        ((AbstractButton) find(panel, "Recent Deaths")).doClick(0);
        assertNotNull("Missing cached page while fetching", find(panel, "First"));
      });
      await("Retrying history...");
      SwingUtilities.invokeAndWait(() -> assertNotNull(find(panel, "First")));
      await("New");
      SwingUtilities.invokeAndWait(() -> {
        assertNull(find(panel, "Retrying history..."));
        panel.onDeactivate();
        panel.onActivate();
        assertNotNull("Lost recovered page when reopening sidebar", find(panel, "New"));
      });
      await("Latest");
    }, first, null, recovered, row(3, now, "Latest") + recovered);
  }

  @Test public void reopeningPicksUpClipsViewedInASecondClient() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var other = new FavoriteReplays(() -> root);
    String page = row(24, System.currentTimeMillis(), "First");
    withHistory(() -> {
      await("First");
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(find(find(panel, "First").getParent().getParent(), "Play"));
        panel.onDeactivate();
      });
      other.markViewed(new java.util.UUID(0, 24));
      SwingUtilities.invokeAndWait(panel::onActivate);
      await("Replay");
      SwingUtilities.invokeAndWait(() ->
          assertNotNull(find(find(panel, "First").getParent().getParent(), "Replay")));
    }, page, page);
  }

  @Test public void repeatedGatewayErrorsRecoverOnTheirOwn() throws Exception {
    withHistory(() -> {
      await("History unavailable");
      await("Back", 8);
      SwingUtilities.invokeAndWait(() -> assertNull(find(panel, "History unavailable")));
    }, "502", "502", row(1, System.currentTimeMillis(), "Back"));
  }

  @Test public void aServerDelayIsRespectedBeforeRetryingAnExpiredPage() throws Exception {
    withHistory(() -> {
      await("Expiring");
      long start = System.nanoTime();
      SwingUtilities.invokeAndWait(panel::refreshArchive);
      await("Retrying history...");
      await("History unavailable");
      await("Fresh");
      assertTrue(System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(3));
    }, row(1, System.currentTimeMillis() - ReplayArchiveClient.RETENTION_MS + 1700, "Expiring"),
        "503", row(2, System.currentTimeMillis(), "Fresh"));
  }

  @Test public void retryStopsWhenSwitchingToLocalDeaths() throws Exception {
    withHistory(() -> {
      await("First");
      SwingUtilities.invokeAndWait(panel::refreshArchive);
      await("Retrying history...");
      SwingUtilities.invokeAndWait(() -> ((AbstractButton) find(panel, "Local Deaths")).doClick(0));
      Thread.sleep(1900);
    }, row(1, System.currentTimeMillis(), "First"), null);
  }

  @Test public void inactiveFilterChangeInvalidatesPreviousPageBeforeReopening() throws Exception {
    long now = System.currentTimeMillis();
    withHistory(() -> {
      await("Old");
      SwingUtilities.invokeAndWait(() -> {
        panel.onDeactivate();
        panel.filtersChanged();
        panel.onActivate();
        assertNull("Previous audience flashed on screen", find(panel, "Old"));
      });
      await("Current");
      SwingUtilities.invokeAndWait(() -> assertNull(find(panel, "Old")));
    }, row(1, now, "Old"), row(2, now, "Current"));
  }

  private interface HistoryCheck { void run() throws Exception; }

  private void withHistory(HistoryCheck check, String... pages) throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var favorites = new FavoriteReplays(() -> root);
    var requests = new AtomicInteger();
    var http = mockHistory(requests, pages);
    try (var engine = new ReplayEngine(new Listener())) {
      engine.setRelayMode(http, HttpUrl.get("https://relay.example.test/events"), false, favorites);
      SwingUtilities.invokeAndWait(() -> {
        panel = new ReplayHistoryPanel(engine, favorites, new DownloadedReplays(() -> root, System::currentTimeMillis),
            entry -> CompletableFuture.completedFuture(true), death -> {}, entry -> {}, demo -> {}, () -> true, b -> {});
        panel.onActivate();
      });
      try {
        check.run();
        assertEquals(pages.length, requests.get());
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    } finally {
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  private static OkHttpClient mockHistory(AtomicInteger requests, String[] pages) {
    return new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      boolean history = request.url().queryParameter("history") != null;
      if (history && !request.url().queryParameterNames().equals(java.util.Set.of("history", "sort", "rank")))
        throw new java.io.IOException("Unexpected history parameter");
      if (request.url().queryParameter("replay") != null)
        throw new java.io.IOException("Unexpected replay download");
      int index = history ? requests.getAndIncrement() : -1;
      if (index >= pages.length) throw new java.io.IOException("Unexpected refresh");
      String page = history ? pages[index] : "";
      if (page == null) throw new java.io.IOException("Archive unavailable");
      var response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1);
      int status = history ? 200 : 204;
      if ("502".equals(page)) status = 502;
      if ("503".equals(page)) {
        status = 503;
        response.header("Retry-After", "3");
      }
      return response.code(status).message("Mock").header("HCW-Cursor", "1")
          .header(ReplayArchiveClient.HEADER, "1").body(ResponseBody.create(null, page)).build();
    }).build();
  }

  @Test public void arrivalBurstRefreshesOnceAndCachesEveryReplay() throws Exception {
    long now = System.currentTimeMillis();
    byte[] data = ReplayCodec.encodeForRelay(ReplayFixture.clip(243), true);
    ReplayClip clip = ReplayCodec.decode(data);
    clip.fromRelay = true;
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var cache = new DownloadedReplays(() -> root, System::currentTimeMillis);
    withHistory(() -> {
      await("First");
      SwingUtilities.invokeAndWait(() -> {
        for (int i = 1; i <= 8; i++)
          panel.received(new RecentDeaths.Death(new java.util.UUID(0, i), clip, data, now, Long.MAX_VALUE, true));
      });
      await("Latest");
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (cache.load().size() < 8 && System.nanoTime() < deadline) Thread.sleep(25);
      assertEquals("All arrivals must be cached", 8, cache.load().size());
      Thread.sleep(200);
    }, row(1, now, "First"), row(2, now, "Latest"));
  }

  @Test public void switchToLocalCancelsQueuedArrivalRefresh() throws Exception {
    long now = System.currentTimeMillis();
    byte[] data = ReplayCodec.encodeForRelay(ReplayFixture.clip(243), true);
    ReplayClip clip = ReplayCodec.decode(data);
    clip.fromRelay = true;
    withHistory(() -> {
      await("First");
      SwingUtilities.invokeAndWait(() -> {
        panel.received(new RecentDeaths.Death(new java.util.UUID(0, 7), clip, data, now, Long.MAX_VALUE, true));
        ((AbstractButton) find(panel, "Local Deaths")).doClick(0);
        assertNull(find(panel, "First"));
      });
      Thread.sleep(200);
    }, row(1, now, "First"));
  }
  @Test public void rankedArchivePageCannotUseTheSameRowTwice() {
    String data = row(10, 123, "First") + row(10, 124, "Duplicate").replace("1800", "1700");
    assertThrows(java.io.IOException.class, () -> ReplayArchiveClient.parsePage(
        data.getBytes(java.nio.charset.StandardCharsets.US_ASCII), ReplayArchiveClient.Order.TOTAL, null));
  }

  @Test public void visibleArchiveRowExpiresWithoutRequestingAnotherPage() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var favorites = new FavoriteReplays(() -> root);
    var requests = new AtomicInteger();
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      if (request.url().queryParameter("history") == null) throw new java.io.IOException("No relay");
      requests.incrementAndGet();
      String expiring = row(10, System.currentTimeMillis() - ReplayArchiveClient.RETENTION_MS + 1500, "Expiring");
      return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
          .code(200).message("Mock").header(ReplayArchiveClient.HEADER, "1")
          .body(ResponseBody.create(null, expiring)).build();
    }).build();
    try (var engine = new ReplayEngine(new Listener())) {
      engine.setRelayMode(http, HttpUrl.get("https://relay.example.test/events"), false, favorites);
      SwingUtilities.invokeAndWait(() -> {
        panel = new ReplayHistoryPanel(engine, favorites, new DownloadedReplays(() -> root, System::currentTimeMillis),
            entry -> CompletableFuture.completedFuture(true), death -> {}, entry -> {}, demo -> {}, () -> true, b -> {});
        panel.onActivate();
      });
      try {
        await("Expiring");
        await("No matching shared replays");
        SwingUtilities.invokeAndWait(() -> assertNull(find(panel, "Expiring")));
        assertEquals(1, requests.get());
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    } finally {
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  @Test public void shareEligibilitySignalsOnlyRealCharacterChanges() {
    var changes = new AtomicInteger();
    try (var engine = new ReplayEngine(new Listener() {
      @Override public void historyChanged() { changes.incrementAndGet(); }
    })) {
      var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
      engine.setRelayMode(null, null, false, new FavoriteReplays(() -> root));
      engine.localPlayerName("Test Hero");
      engine.localPlayerName("test_hero");
      assertEquals(1, changes.get());
      engine.setClientRevision(0);
      engine.setClientRevision(0);
      assertEquals(2, changes.get());
    }
  }

  private static String row(int id, long at, String name) {
    return id + "\t" + at + "\t243\t0\t" + name + "\t1800\t-1\n";
  }

  private Component await(String text) throws Exception {
    return await(text, 5);
  }

  private Component await(String text, int seconds) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
    var result = new AtomicReference<Component>();
    while (System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(() -> result.set(find(panel, text)));
      if (result.get() != null) return result.get();
      Thread.sleep(10);
    }
    throw new AssertionError("Missing row: " + text);
  }

  private static Component find(Container parent, String text) {
    for (Component child : parent.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JLabel && text.equals(((JLabel) child).getText())) return child;
      if (child instanceof AbstractButton && text.equals(((AbstractButton) child).getText())) return child;
      if (child instanceof Container) {
        Component found = find((Container) child, text);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static class Listener implements PackedFrames.Listener {
    public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {}
    public void open(int id, ReplayClip clip, boolean cached) {}
    public void frame(byte[] frame) {}
    public void end() {}
    public void death() {}
    public void notice(String message) {}
  }
}
