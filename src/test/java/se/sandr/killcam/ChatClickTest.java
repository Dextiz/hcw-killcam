package se.sandr.killcam;

import java.awt.Rectangle;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.Menu;
import net.runelite.api.MenuAction;
import net.runelite.api.MenuEntry;
import net.runelite.api.MessageNode;
import net.runelite.api.Point;
import net.runelite.api.events.PostMenuSort;
import net.runelite.api.widgets.Widget;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.junit.Test;
import static org.junit.Assert.*;

/** Exercises relay decoding, the RuneLite chat menu callback and playback without network or a running game. */
public class ChatClickTest {
  private final LinkedBlockingQueue<RecentDeaths.Death> links = new LinkedBlockingQueue<>();
  private final CountDownLatch frame = new CountDownLatch(1);
  private final AtomicReference<ReplayClip> opened = new AtomicReference<>();
  private final AtomicInteger notices = new AtomicInteger(), sounds = new AtomicInteger();
  private final ReplayEngine.Listener listener = new ReplayEngine.Listener() {
    public void announcement(HcwNotice notice) { notices.incrementAndGet(); }
    public void newDeath(RecentDeaths.Death death) { links.offer(death); }
    public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
      ReplayFixture.loadPlayer(assets);
      assets.ready();
    }
    public void open(int id, ReplayClip clip, boolean cached) { opened.set(clip); }
    public void frame(byte[] data) { frame.countDown(); }
    public void death() { sounds.incrementAndGet(); }
    public void end() {}
    public void notice(String notice) {}
  };

  private static void receive(ReplayEngine engine, ReplayRelay.Event event) throws Exception {
    var method = ReplayEngine.class.getDeclaredMethod("receive", ReplayRelay.Event.class);
    method.setAccessible(true);
    var field = ReplayEngine.class.getDeclaredField("worker");
    field.setAccessible(true);
    var worker = (ExecutorService)field.get(engine);
    worker.submit(() -> method.invoke(engine, event)).get(5, TimeUnit.SECONDS);
    // Both audience checks run synchronously in this harness and enqueue their result on the worker.
    worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
  }

  private static <T> T mock(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
  }

  private static final class ChatBox {
    private String text;
    private int rows;
    private Point cursor = new Point(35, 90);
    private Consumer<MenuEntry> action;
    private final MenuEntry entry = mock(MenuEntry.class, this::configure);
    private final Menu menu = mock(Menu.class, (p, method, args) -> {
      assertEquals("createMenuEntry", method.getName());
      assertEquals(-1, args[0]);
      return entry;
    });

    @SuppressWarnings("unchecked")
    private Object configure(Object proxy, java.lang.reflect.Method method, Object[] args) {
      switch (method.getName()) {
        case "setOption": assertEquals("Play Kill Cam", args[0]); break;
        case "setType": assertEquals(MenuAction.RUNELITE, args[0]); break;
        case "setForceLeftClick": assertEquals(true, args[0]); break;
        case "onClick": action = (Consumer<MenuEntry>)args[0]; break;
        default: throw new AssertionError(method.getName());
      }
      return proxy;
    }

    private final Widget message = mock(Widget.class, (p, method, args) -> {
      switch (method.getName()) {
        case "getIndex": return 5;
        case "isHidden": return false;
        case "getBounds": return new Rectangle(0, 10, 500, 20);
        case "getText": return "[17:42:11] " + text;
        default: throw new AssertionError(method.getName());
      }
    });
    private final Widget chat = mock(Widget.class, (p, method, args) -> {
      switch (method.getName()) {
        case "isHidden": return false;
        case "getBounds": return new Rectangle(0, 0, 500, 100);
        case "getDynamicChildren": return new Widget[]{null, message};
        default: throw new AssertionError(method.getName());
      }
    });
    private final Client client = mock(Client.class, (p, method, args) -> {
      switch (method.getName()) {
        case "getWidget": return chat;
        case "getMouseCanvasPosition": return cursor;
        case "getMenu": return menu;
        case "refreshChat": return null;
        case "addChatMessage":
          rows++;
          assertEquals(ChatMessageType.GAMEMESSAGE, args[0]);
          assertEquals(false, args[4]);
          text = (String)args[2];
          return mock(MessageNode.class, (node, m, a) -> {
            switch (m.getName()) {
              case "getId": return 42;
              case "getValue": return text;
              case "getRuneLiteFormatMessage": return null;
              case "setValue": text = (String)a[0]; return null;
              default: throw new AssertionError(m.getName());
            }
          });
        default: throw new AssertionError(method.getName());
      }
    });
  }

  @Test public void manualLinkPlaysTheReceivedClipOnRegularWorldWithAnnouncementsAndAlertsOff() throws Exception {
    clickReceivedReplay(false, false);
  }

  @Test public void lateReplayMakesTheExistingNoticePlayableAfterTheWait() throws Exception {
    clickReceivedReplay(true, false);
  }

  @Test public void lateAnnouncementKeepsTheOriginalLinkPlayable() throws Exception {
    clickReceivedReplay(true, true);
  }

  private void clickReceivedReplay(boolean merged, boolean replayFirst) throws Exception {
    var runtime = new KillCamRuntime();
    var box = new ChatBox();
    try (var engine = new ReplayEngine(listener)) {
      engine.setClientRevision(243);
      engine.display(KillCamConfig.Display.NONE);
      engine.regularWorld(true);
      engine.notices(merged);
      var clip = ReplayFixture.clip(243);
      receive(engine, new ReplayRelay.Event(ReplayCodec.encodeForRelay(clip), null, 0));
      var death = links.poll(5, TimeUnit.SECONDS);
      assertNotNull(death);
      assertEquals(0, engine.inbox.count());
      assertEquals(0, sounds.get());
      assertNull(opened.get());

      var field = KillCamRuntime.class.getDeclaredField("engine");
      field.setAccessible(true);
      field.set(runtime, engine);
      var client = KillCamRuntime.class.getDeclaredField("client");
      client.setAccessible(true);
      client.set(runtime, box.client);
      var chat = KillCamRuntime.class.getDeclaredField("replayChat");
      chat.setAccessible(true);
      ReplayChat rows = (ReplayChat)chat.get(runtime);
      if (merged) {
        int time = (int)(death.receivedAt / 1000);
        var notice = HcwNotice.parse("HCW Demo(975) was killed in Varlamore.", time);
        assertNotNull(notice);
        if (replayFirst) rows.ready(box.client, death);
        // Announcement timestamps use wall time. The chat timer uses the client's monotonic clock.
        long start = KillCamRuntime.now();
        rows.announcement(box.client, notice, start);
        rows.tick(box.client, start + 21_000);
        if (!replayFirst) assertTrue(box.text.contains("No Kill Cam available yet"));
      }
      rows.ready(box.client, death);
      assertEquals(1, box.rows);
      assertEquals(merged, box.text.contains("Varlamore"));
      assertTrue(box.text.contains("Click to play"));
      assertFalse(box.text.contains("No Kill Cam available yet"));

      runtime.onPostMenuSort(new PostMenuSort());
      assertNull("Mouse is over another line", box.action);
      box.cursor = new Point(35, 15);
      runtime.onPostMenuSort(new PostMenuSort());
      assertNotNull(box.action);
      assertNull("Hover must not start playback", opened.get());
      box.action.accept(box.entry);
      assertTrue("No rendered frame from chat click", frame.await(6, TimeUnit.SECONDS));
      assertEquals(clip.name, opened.get().name);
      assertEquals(death.id, opened.get().playedId);
      assertEquals(0, sounds.get());
    }
  }

  @Test public void relayedAnnouncementsRequireBothOptInAndARegularWorld() throws Exception {
    int time = (int)(System.currentTimeMillis() / 1000);
    var message = HcwNotice.parse("Example(975) was killed in Varlamore.", time);
    assertNotNull(message);
    try (var engine = new ReplayEngine(listener)) {
      for (boolean regular : new boolean[]{false, true}) {
        for (boolean enabled : new boolean[]{false, true}) {
          engine.regularWorld(regular);
          engine.notices(enabled);
          receive(engine, new ReplayRelay.Event(null, null, time, 0, 0, message));
          assertEquals(regular && enabled ? 1 : 0, notices.getAndSet(0));
          assertTrue(links.isEmpty());
          assertEquals(0, engine.inbox.count());
          assertNull(opened.get());
        }
      }
    }
  }

  @Test public void oneManualLinkAndOneAlertRegardlessOfOrderOnRegularWorld() throws Exception {
    int time = (int)(System.currentTimeMillis() / 1000);
    var message = HcwNotice.parse("HCW Demo(975) was killed in Varlamore.", time);
    assertNotNull(message);
    byte[] data = ReplayCodec.encodeForRelay(ReplayFixture.clip(243));
    for (boolean replayFirst : new boolean[]{true, false}) {
      try (var engine = new ReplayEngine(listener)) {
        engine.setClientRevision(243);
        engine.display(KillCamConfig.Display.CAMERA);
        engine.regularWorld(true);
        engine.notices(true);
        var announcement = new ReplayRelay.Event(null, null, time, 0, 0, message);
        var replay = new ReplayRelay.Event(data, null, 0, 37, 0);
        receive(engine, replayFirst ? replay : announcement);
        assertEquals(0, sounds.get());
        assertEquals(0, engine.inbox.count());
        assertEquals(replayFirst ? 1 : 0, links.size());
        receive(engine, replayFirst ? announcement : replay);
        assertEquals(1, notices.getAndSet(0));
        assertEquals(1, sounds.getAndSet(0));
        assertEquals(1, engine.inbox.count());
        assertEquals(1, links.size());
        assertEquals(engine.inbox.first(), links.remove().id);
        assertNull(opened.get());
      }
    }
  }

  @Test public void noticeHeaderTracksOptInAndWorldWithoutConnectingToTheNetwork() throws Exception {
    var requests = new LinkedBlockingQueue<Request>();
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      requests.add(chain.request());
      throw new java.io.IOException("Test intercepted poll");
    }).build();
    try (var engine = new ReplayEngine(listener)) {
      engine.setClientRevision(243);
      engine.notices(true);
      engine.setRelayMode(http, HttpUrl.get("https://relay.example.test/events"), false, null);
      for (int step = 0; step < 5; step++) {
        switch (step) {
          case 1: engine.regularWorld(true); break;
          case 2: engine.notices(false); break;
          case 3: engine.notices(true); break;
          case 4: engine.regularWorld(false); break;
        }
        var request = requests.poll(5, TimeUnit.SECONDS);
        assertNotNull("No request for step " + step, request);
        assertEquals("Step " + step, step == 1 || step == 3 ? "1" : null, request.header(HcwNotice.HEADER));
      }
    } finally {
      http.dispatcher().executorService().shutdown();
    }
  }

  @Test public void disablingAndReenablingTheFeedInvalidatesEarlierNetworkNoticesButKeepsManualPlay() throws Exception {
    int time = (int)(System.currentTimeMillis() / 1000);
    var message = HcwNotice.parse("HCW Demo(975) was killed in Varlamore.", time);
    try (var engine = new ReplayEngine(listener)) {
      engine.setClientRevision(243);
      engine.regularWorld(true);
      engine.notices(true);
      receive(engine, new ReplayRelay.Event(null, null, time, 0, 0, message));
      assertEquals(1, notices.get());
      engine.notices(false);
      engine.notices(true);
      receive(engine, new ReplayRelay.Event(ReplayCodec.encodeForRelay(ReplayFixture.clip(243)), null, 0));
      assertEquals(0, sounds.get());
      assertEquals(0, engine.inbox.count());
      assertEquals(1, links.size());
    }
  }

  @Test public void changingTheRegularWorldOptionLeavesNativeHcwAutoplayIntact() throws Exception {
    int time = (int)(System.currentTimeMillis() / 1000);
    var death = DeathBroadcast.parse("HCW Demo(975) was killed in Varlamore.");
    assertNotNull(death);
    try (var engine = new ReplayEngine(listener)) {
      engine.setClientRevision(243);
      engine.display(KillCamConfig.Display.POPUP);
      engine.regularWorld(false);
      engine.notices(true);
      receive(engine, new ReplayRelay.Event(null, death, time));
      engine.notices(false);
      receive(engine, new ReplayRelay.Event(ReplayCodec.encodeForRelay(ReplayFixture.clip(243)), null, 0));
      assertTrue("Native HCW alert must still autoplay", frame.await(6, TimeUnit.SECONDS));
      assertEquals(1, links.size());
      assertEquals(links.remove().displayName, opened.get().name);
      assertTrue(opened.get().fromRelay);
      assertEquals(0, notices.get());
    }
  }
}
