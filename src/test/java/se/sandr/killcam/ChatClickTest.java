package se.sandr.killcam;

import java.awt.Rectangle;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.runelite.api.ChatLineBuffer;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.Menu;
import net.runelite.api.MenuAction;
import net.runelite.api.MenuEntry;
import net.runelite.api.MessageNode;
import net.runelite.api.Point;
import net.runelite.api.events.PostMenuSort;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.eventbus.EventBus;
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
    public void frame(ReplayRaster data) { frame.countDown(); }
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
    private int textSlot;
    private boolean hidden, withSender, formatted;
    private String timestamp = "[17:42:11] ";
    private String rendered;
    private final Map<Integer, ChatLineBuffer> messages = new HashMap<>();
    private final EventBus events = new EventBus(error -> { throw new AssertionError(error); });

    ReplayChat attach(ReplayEngine engine) throws Exception {
      var runtime = new KillCamRuntime();
      var field = KillCamRuntime.class.getDeclaredField("engine");
      field.setAccessible(true);
      field.set(runtime, engine);
      var api = KillCamRuntime.class.getDeclaredField("client");
      api.setAccessible(true);
      api.set(runtime, client);
      var config = KillCamRuntime.class.getDeclaredField("config");
      config.setAccessible(true);
      config.set(runtime, new KillCamConfig() {});
      var chatField = KillCamRuntime.class.getDeclaredField("replayChat");
      chatField.setAccessible(true);
      events.register(runtime);
      return (ReplayChat)chatField.get(runtime);
    }

    void hover() {
      action = null;
      events.post(new PostMenuSort());
    }
    private Point cursor = new Point(35, 90);
    private Consumer<MenuEntry> action;
    private final MenuEntry entry = mock(MenuEntry.class, this::configure);
    private final Menu menu = mock(Menu.class, (p, method, args) -> {
      if ("getMenuEntries".equals(method.getName())) return new MenuEntry[0];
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
        case "onClick":
          assertNull("Only one entry per row", action);
          action = (Consumer<MenuEntry>)args[0];
          break;
        default: throw new AssertionError(method.getName());
      }
      return proxy;
    }

    private final Widget message = mock(Widget.class, (p, method, args) -> {
      switch (method.getName()) {
        case "getIndex": return 4 + textSlot;
        case "isHidden": return hidden;
        case "getBounds": return new Rectangle(3, 10, 497, 28);
        case "getText":
          if (rendered != null) return rendered;
          return timestamp + (formatted ? text.replace(' ', '\u00a0') : text);
        default: throw new AssertionError(method.getName());
      }
    });
    private final Widget sender = mock(Widget.class, (p, method, args) -> {
      switch (method.getName()) {
        case "getIndex": return textSlot == 0 ? 5 : 4;
        case "isHidden": return !withSender;
        case "getBounds": return new Rectangle(3, 10, 497, 28);
        case "getText": return withSender ? "Another player:" : "";
        default: throw new AssertionError(method.getName());
      }
    });
    private Widget[] parts() {
      // Game messages occupy 4*n, with 4*n+1 hidden. A player line has both a sender and a body.
      Widget[] cells = new Widget[8];
      cells[textSlot == 0 ? 5 : 4] = sender;
      cells[4 + textSlot] = message;
      return cells;
    }
    private final Widget chat = mock(Widget.class, (p, method, args) -> {
      switch (method.getName()) {
        case "isHidden": return false;
        case "getBounds": return new Rectangle(0, 0, 500, 100);
        case "getChildren":
        case "getDynamicChildren": return parts();
        default: throw new AssertionError(method.getName());
      }
    });
    private final Client client = mock(Client.class, (p, method, args) -> {
      switch (method.getName()) {
        case "getWidget": assertEquals(InterfaceID.Chatbox.SCROLLAREA, args[0]); return chat;
        case "getMouseCanvasPosition": return cursor;
        case "getMenu": return menu;
        case "getRevision": return 243;
        case "getChatLineMap": return messages;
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

  @Test public void secondTextSlotStillWorksWhenTheFirstIsHidden() throws Exception {
    var box = new ChatBox();
    box.textSlot = 1;
    clickReceivedReplay(false, false, box);
  }

  @Test public void clickWorksWithNonBreakingSpacesOnBothLinesOfAWrappedAnnouncement() throws Exception {
    var box = new ChatBox();
    box.formatted = true;
    box.timestamp = "<col=aaaaaa>[2026-12-21 05:42:11 PM]</col>\u00a0";
    clickReceivedReplay(true, false, box);
  }

  @Test public void lateReplayMakesTheExistingNoticePlayableAfterTheWait() throws Exception {
    clickReceivedReplay(true, false);
  }

  @Test public void lateAnnouncementKeepsTheOriginalLinkPlayable() throws Exception {
    clickReceivedReplay(true, true);
  }

  private void clickReceivedReplay(boolean merged, boolean replayFirst) throws Exception {
    clickReceivedReplay(merged, replayFirst, new ChatBox());
  }

  private void clickReceivedReplay(boolean merged, boolean replayFirst, ChatBox box) throws Exception {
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

      ReplayChat rows = box.attach(engine);
      if (merged) {
        int time = (int)(death.receivedAt / 1000);
        var notice = HcwNotice.parse("HCW Demo(975) was killed in Varlamore.", time);
        assertNotNull(notice);
        if (replayFirst) rows.ready(box.client, death);
        // Announcement timestamps use wall time. The chat timer uses the client's monotonic clock.
        long start = KillCamRuntime.now();
        rows.announcement(box.client, notice, start);
        rows.expire(start + 21_000);
        if (!replayFirst) assertEquals("[HCW] " + notice.text, DeathBroadcast.plain(box.text));
      }
      rows.ready(box.client, death);
      assertEquals(1, box.rows);
      assertEquals(merged, box.text.contains("Varlamore"));
      assertTrue(box.text.contains("Click to play"));

      box.hover();
      assertNull("Mouse is over another line", box.action);
      box.cursor = new Point(194, 15);
      box.hidden = true;
      box.hover();
      assertNull("Hidden chat must not offer replay actions", box.action);
      box.hidden = false;
      int originalSlot = box.textSlot;
      box.textSlot = 1;
      box.withSender = true;
      box.hover();
      assertNull("Player chat copying the link must not become clickable", box.action);
      box.withSender = false;
      box.textSlot = 2;
      box.hover();
      assertNull("Clan tags are not game messages", box.action);
      box.textSlot = originalSlot;
      box.rendered = "New Kill Cam for Unrelated - Click to play";
      box.hover();
      assertNull("Unregistered link", box.action);
      box.rendered = null;
      box.hover();
      assertNotNull("No Play Kill Cam on the visible text", box.action);
      box.cursor = new Point(182, 32);
      box.hover();
      assertNotNull("No Play Kill Cam on the second line", box.action);
      assertNull("Hover must not start playback", opened.get());
      box.rendered = "Another message after scrolling";
      box.action.accept(box.entry);
      assertTrue("No rendered frame from chat click", frame.await(6, TimeUnit.SECONDS));
      assertEquals(clip.name, opened.get().name);
      assertEquals(death.id, opened.get().playedId);
      assertEquals(0, sounds.get());
    }
  }

  @Test public void nativeGameLineUsesItsFirstTextCellAndRequiresAnActualAnnouncement() throws Exception {
    var box = new ChatBox();
    int time = (int)(System.currentTimeMillis() / 1000);
    String line = "HCW Demo(975) was killed in Varlamore.";
    try (var engine = new ReplayEngine(listener)) {
      engine.setClientRevision(243);
      engine.regularWorld(false);
      engine.display(KillCamConfig.Display.NONE);
      receive(engine, new ReplayRelay.Event(null, DeathBroadcast.parse(line), time));
      receive(engine, new ReplayRelay.Event(ReplayCodec.encodeForRelay(ReplayFixture.clip(243)), null, 0));
      var death = links.poll(4, TimeUnit.SECONDS);
      assertNotNull(death);
      box.attach(engine);
      box.cursor = new Point(169, 18);
      box.rendered = "[17:42:11] <col=ef6b15>" + line + "</col>";
      box.hover();
      assertNull("A message without a matching game node must not play", box.action);

      MessageNode node = mock(MessageNode.class, (p, m, args) -> {
        switch (m.getName()) {
          case "getValue": return "@mes_hl_ora@" + line;
          case "getTimestamp": return time;
          default: throw new AssertionError(m.getName());
        }
      });
      box.messages.put(ChatMessageType.GAMEMESSAGE.getType(), mock(ChatLineBuffer.class, (p, m, args) -> {
        assertEquals("getLines", m.getName());
        return new MessageNode[]{node};
      }));
      box.hover();
      assertNotNull(box.action);
      assertNull(opened.get());
      box.action.accept(box.entry);
      assertTrue(frame.await(6, TimeUnit.SECONDS));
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
