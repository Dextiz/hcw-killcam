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

  @Test public void refreshKeepsExistingRowsAndDiscardsResponsesFromThePreviousTab() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var favorites = new FavoriteReplays(() -> root);
    long now = System.currentTimeMillis();
    String first = row(1, now, "First");
    String both = row(2, now, "Second") + first;
    String[] pages = {first, both, row(5, now, "Newest") + both, row(3, now, "Stale"), row(4, now, "Current"), null};
    var requests = new AtomicInteger();
    var http = mockHistory(requests, pages);
    // Suspend audience filtering, so the in-flight response cannot win a timing race with Swing.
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
          // Several arrivals while the response is pending require just one follow-up.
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
      Thread.sleep(1900); // Longer than the first retry. withHistory checks the exact request count.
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
        // A new HTTP response cannot reach the EDT during this callback.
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

  private static class Listener implements ReplayEngine.Listener {
    public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {}
    public void open(int id, ReplayClip clip, boolean cached) {}
    public void frame(ReplayRaster frame) {}
    public void end() {}
    public void death() {}
    public void notice(String message) {}
  }
}
