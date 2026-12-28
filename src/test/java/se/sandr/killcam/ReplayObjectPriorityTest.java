package se.sandr.killcam;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.Model;
import net.runelite.api.Point;
import net.runelite.api.Scene;
import net.runelite.api.Tile;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.ObjectID;
import org.junit.Test;
import se.sandr.killcam.ReplayArena.Prop;
import se.sandr.killcam.ReplayArena.PropKey;
import se.sandr.killcam.ReplayArena.Snapshot;

public class ReplayObjectPriorityTest {
  private static final int C = 32, BASE = 3200, EDGE = C - 13;
  private static final int DECK = ObjectID.DS2_BATTLE_DECKING_1;
  private static final int FLOOR = ObjectID.TOA_WARDENS_WARPED_LVL0_21;
  private static final int BROKEN = ObjectID.TOA_WARDENS_P3_BROKENTILE01;
  private final Tile[][][] tiles = new Tile[1][104][104];
  private final Model model = stub(Model.class, Map.of());
  private final Scene scene = stub(Scene.class, Map.of("getTiles", () -> tiles));
  private final WorldView view = stub(WorldView.class, Map.of("getScene", () -> scene,
      "getBaseX", () -> BASE, "getBaseY", () -> BASE));
  private final Client client = stub(Client.class, Map.of());
  private final ReplayObjectsCapture capture = new ReplayObjectsCapture();

  private static <T> T stub(Class<T> type, Map<String, Supplier<?>> handlers) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
      Supplier<?> handler = handlers.get(method.getName());
      return handler == null ? null : handler.get();
    }));
  }

  private static LocalPoint local(int x, int y) {
    return new LocalPoint(128 * x + 64, 128 * y + 64, 0);
  }

  private GameObject set(int x, int y, int id) {
    var obj = stub(GameObject.class, Map.of("getId", () -> id, "getConfig", () -> 10,
        "getRenderable", () -> model, "getSceneMinLocation", () -> new Point(x, y),
        "getWorldLocation", () -> new WorldPoint(BASE + x, BASE + y, 0),
        "getLocalLocation", () -> local(x, y), "getZ", () -> -384));
    tiles[0][x][y] = stub(Tile.class, Map.of("getGameObjects", () -> new GameObject[]{obj}));
    return obj;
  }

  private List<Prop> sample(int x) {
    return capture.sample(client, view, local(x, C), 0, new WorldPoint(BASE + x, BASE + C, 0));
  }

  private static Snapshot snapshot(List<Prop> props) {
    return new Snapshot(List.of(), List.of(), List.of(), props);
  }

  @Test public void removedDeckStaysHiddenAcrossScanBoundaryAndReturn() throws Exception {
    var deck = set(EDGE, C, DECK);
    assertTrue(sample(C).isEmpty());
    tiles[0][EDGE][C] = null;
    capture.changed(deck);
    var clip = ReplayFixture.clip(243);
    clip.rich = clip.localMotion = true;
    clip.arena.observe(1000, snapshot(sample(C)));
    clip.arena.observe(2800, snapshot(sample(C + 5)));
    clip.arena.observe(4600, snapshot(sample(C)));
    var recorded = ReplayCodec.decode(ReplayCodec.encodePrivate(clip));
    var playback = new ReplayArenaPlayback(recorded);
    var p = new ReplayLand.Scenery();
    p.id = DECK;
    p.type = 10;
    p.x = EDGE;
    p.y = C;
    var cached = new ReplayLand.TerrainProp(p, BASE, BASE);
    for (int time : new int[]{1000, 4600, 2800})
      assertTrue("removed at " + time, playback.replaces(playback.frameAt(time, 0), cached, Map.of()));
    capture.reset();
    assertTrue(sample(C).isEmpty());
  }

  @Test public void returningToAnEdgeUsesTheCurrentSceneAndPreservesAnAbsentDeck() {
    int x = C - ReplayGround.RADIUS;
    var deck = set(x, C, DECK);
    sample(C);
    tiles[0][x][C] = null;
    capture.changed(deck);
    var removed = Prop.absent(new PropKey(BASE + x, BASE + C, DECK, 10));
    assertEquals(List.of(removed), sample(C));
    assertTrue(sample(C + 1).isEmpty());
    assertEquals(List.of(removed), sample(C));
    assertTrue(sample(C + 1).isEmpty());
    capture.changed(set(x, C, DECK));
    assertFalse(sample(C).contains(removed));
  }

  @Test public void wardenTilesAtTheNewEdgeTrackRemovalReplacementAndMovement() {
    int x = C - 17, y = C + 17;
    var before = set(x, y, FLOOR);
    assertTrue(sample(C).isEmpty());
    capture.changed(before);
    capture.changed(set(x, y, BROKEN));
    var props = sample(C);
    assertTrue(props.stream().anyMatch(p -> p.key.id == FLOOR && p.model < 0));
    assertTrue(props.stream().anyMatch(p -> p.model == BROKEN));
    assertSame(props, sample(C));
    assertTrue(sample(C + 12).stream().anyMatch(p -> p.model == BROKEN));
    assertTrue(sample(C + 18).isEmpty());
  }

  @Test public void allFourCornersOfTheRecordedSquareIncludeBreaksAndReplacements() throws Exception {
    var objects = new ArrayList<GameObject>();
    for (int dx : new int[]{-29,29}) for (int dy : new int[]{-29,29}) objects.add(set(C + dx, C + dy, FLOOR));
    var outside = set(C + 30, C, FLOOR);
    assertTrue(sample(C).isEmpty());
    for (var before : objects) {
      var p = before.getSceneMinLocation();
      capture.changed(before);
      capture.changed(set(p.getX(), p.getY(), BROKEN));
    }
    capture.changed(outside);
    capture.changed(set(C + 30, C, BROKEN));
    var props = sample(C);
    assertEquals(4, props.stream().filter(p -> p.key.id == FLOOR && p.model < 0).count());
    assertEquals(4, props.stream().filter(p -> p.model == BROKEN).count());
    assertSame(props, sample(C));
    var clip = ReplaySceneTransferTest.recording();
    clip.arena.observe(1000, snapshot(props));
    var current = RealViewPacket.forUpload(ReplaySceneTransferTest.upload(clip, false, true), true, true);
    assertEquals(props, current.publicClip().arena.frames.get(0).snapshot.props);
  }

  @Test public void walkingOnlyScansNewRowsAndColumns() {
    var reads = new java.util.concurrent.atomic.AtomicInteger();
    var tile = stub(Tile.class, Map.of("getGameObjects", () -> {
      reads.incrementAndGet();
      return null;
    }));
    for (var row : tiles[0]) java.util.Arrays.fill(row, tile);
    sample(C);
    assertEquals(59 * 59, reads.getAndSet(0));
    sample(C);
    assertEquals(0, reads.getAndSet(0));
    sample(C + 1);
    assertEquals(59, reads.getAndSet(0));
    capture.sample(client, view, local(C - 1, C + 3), 0, new WorldPoint(BASE + C - 1, BASE + C + 3, 0));
    assertEquals(59 * 5 - 2 * 3, reads.getAndSet(0));
    sample(C);
    assertEquals(59 * 4 - 3, reads.getAndSet(0));
  }

  @Test public void aSingleStepMovesTheOuterEdgeAndDoesNotInventAnObjectRemoval() {
    var before = set(C + 30, C - 29, FLOOR);
    set(C - 29, C, DECK);
    sample(C);
    assertTrue(sample(C + 1).isEmpty());
    capture.changed(before);
    capture.changed(set(C + 30, C - 29, BROKEN));
    var props = sample(C + 1);
    assertEquals(2, props.size());
    assertTrue(props.stream().anyMatch(p -> p.key.id == FLOOR && p.model < 0));
    assertTrue(props.stream().anyMatch(p -> p.model == BROKEN));
  }

  @Test public void widerHazardScanKeepsThePlayersOwnTileUnderPressure() {
    int warning = ObjectID.PRIF_GAUNTLET_FLOOR_TILE_01_WARNING_HM;
    set(C + 23, C - 23, warning);
    set(C + 24, C - 23, warning);
    var edge = ReplayArenaCapture.readFloor(view, local(C, C), 0);
    assertEquals(2, edge.size());
    assertEquals(BASE + C + 23, edge.get(0).x);
    set(C + 29, C - 29, warning);
    set(C + 30, C - 29, warning);
    edge = ReplayArenaCapture.readFloor(view, local(C, C), 0);
    assertEquals(3, edge.size());
    assertEquals(BASE + C + 29, edge.get(2).x);
    for (int x = C - 23; x < C - 12; x++) for (int y = C - 15; y < C + 15; y++) set(x, y, warning);
    set(C, C, warning);
    var crowded = ReplayArenaCapture.readFloor(view, local(C, C), 0);
    assertEquals(ReplayArena.MAX_FLOORS, crowded.size());
    assertEquals(BASE + C, crowded.get(0).x);
    assertEquals(BASE + C, crowded.get(0).y);
  }

  @Test public void respawnJustOutsideTheScanIsNotAStaleRemoval() {
    var deck = set(EDGE, C, DECK);
    sample(C);
    tiles[0][EDGE][C] = null;
    capture.changed(deck);
    assertEquals(-1, sample(C).get(0).model);
    sample(C + 8);
    capture.changed(set(EDGE, C, DECK));
    assertTrue(sample(C + 8).stream().noneMatch(p -> p.model < 0));
    assertTrue(sample(C).stream().noneMatch(p -> p.model < 0));
  }

  @Test public void wholeChangesClosestToThePlayerWinWhenFull() throws Exception {
    var original = new ArrayList<GameObject>();
    for (int x = C - 8; x < C; x++) for (int y = C - 4; y < C + 4; y++) original.add(set(x, y, FLOOR));
    assertTrue(sample(C).isEmpty());
    for (var obj : original) {
      var pt = obj.getSceneMinLocation();
      capture.changed(obj);
      capture.changed(set(pt.getX(), pt.getY(), BROKEN));
    }
    var full = sample(C);
    assertEquals(ReplayArena.MAX_PROPS, full.size());
    assertEquals(64, full.stream().filter(p -> p.model == BROKEN).count());
    int underfoot = ObjectID.TOA_WARDENS_P3_BROKENTILE02;
    capture.changed(set(C, C, underfoot));
    var nearest = sample(C);
    assertSame(nearest, sample(C));
    assertTrue(nearest.stream().anyMatch(p -> p.model == underfoot));
    assertEquals(63, nearest.stream().filter(p -> p.model == BROKEN).count());
    for (Prop p : nearest) if (p.model == BROKEN)
      assertTrue(nearest.contains(Prop.absent(new PropKey(p.key.x, p.key.y, FLOOR, 10))));
    var clip = ReplayFixture.clip(243);
    clip.rich = clip.localMotion = true;
    clip.arena.observe(1000, snapshot(full));
    clip.arena.observe(1100, snapshot(nearest));
    var recorded = ReplayCodec.decode(ReplayCodec.encodePrivate(clip));
    assertEquals(nearest, recorded.arena.frames.get(1).snapshot.props);
  }

  @Test public void shortMovementReconsidersOverflowWithoutAnObjectEvent() {
    sample(C);
    for (int x = C - 4; x < C + 4; x++) for (int y = C - 8; y < C + 8; y++)
      capture.changed(set(x, y, BROKEN));
    int edge = ObjectID.TOA_WARDENS_P3_BROKENTILE02;
    capture.changed(set(C + 10, C, edge));
    var first = sample(C);
    assertEquals(ReplayArena.MAX_PROPS, first.size());
    assertTrue(first.stream().noneMatch(p -> p.model == edge));
    var moved = sample(C + 4);
    assertEquals(ReplayArena.MAX_PROPS, moved.size());
    assertTrue(moved.stream().anyMatch(p -> p.model == edge));
    assertEquals(first, sample(C));
  }

  @Test public void manySuccessiveIdsOnOneTileCannotCrowdOutItsLiveObject() {
    sample(C);
    for (int i = 0; i <= ReplayArena.MAX_PROPS; i++) {
      int id = 1000 + i;
      capture.changed(set(C, C, id));
      var props = sample(C);
      assertTrue(props.size() <= ReplayArena.MAX_PROPS);
      assertTrue("current model " + id, props.stream().anyMatch(p -> p.model == id));
    }
  }

  @Test public void changedFringeTileUsesFreshObjectAfterMoving() {
    var before = set(EDGE, C, DECK);
    sample(C);
    tiles[0][EDGE][C] = null;
    capture.changed(before);
    assertEquals(-1, sample(C).get(0).model);
    sample(C + 8);
    capture.changed(set(EDGE, C, BROKEN));
    var props = sample(C + 7);
    assertTrue(props.stream().anyMatch(p -> p.key.id == DECK && p.model < 0));
    assertTrue(props.stream().anyMatch(p -> p.model == BROKEN));
  }
}
