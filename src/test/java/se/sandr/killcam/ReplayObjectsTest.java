package se.sandr.killcam;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import net.runelite.api.Animation;
import net.runelite.api.Client;
import net.runelite.api.DynamicObject;
import net.runelite.api.Model;
import net.runelite.api.NPC;
import net.runelite.api.Renderable;
import net.runelite.api.NPCComposition;
import net.runelite.api.ObjectComposition;
import net.runelite.api.PlayerComposition;
import net.runelite.api.Scene;
import net.runelite.api.Tile;
import net.runelite.api.WallObject;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.ObjectID;
import net.runelite.api.kit.KitType;
import org.junit.Test;
import se.sandr.killcam.ReplayArena.Prop;
import se.sandr.killcam.ReplayArena.PropKey;
import se.sandr.killcam.ReplayArena.Snapshot;
import se.sandr.killcam.cache.definitions.loaders.ObjectLoader;

public class ReplayObjectsTest {
  @Test public void decodesOlmHeadAtItsSignedHeightWithAllModelParts() {
    byte[] data = ByteBuffer.allocate(18)
        .put((byte) 7).put((byte) 3).putInt(32523).putInt(32522).putInt(41459)
        .put((byte) 71).putShort((short) -1).put((byte) 0).array();
    var def = new ObjectLoader().load(ObjectID.OLM_HEAD, data);
    assertArrayEquals(new int[] {32523, 32522, 41459}, new SceneModels(null).objectParts(def, 10));
    assertEquals(-1, def.getOffsetHeight());
    assertEquals(0, def.getOffsetX());
    assertEquals(0, def.getOffsetY());
  }

  @Test public void decodesSignedObjectOffsetsWithoutChangingUnsignedModelIds() {
    byte[] data = ByteBuffer.allocate(14)
        .put((byte) 5).put((byte) 1).putShort((short) 41459)
        .put((byte) 70).putShort(Short.MIN_VALUE)
        .put((byte) 71).putShort(Short.MAX_VALUE)
        .put((byte) 72).putShort((short) -16).put((byte) 0).array();
    var def = new ObjectLoader().load(1, data);
    assertArrayEquals(new int[] {41459}, def.getObjectModels());
    assertEquals(Short.MIN_VALUE, def.getOffsetX());
    assertEquals(Short.MAX_VALUE, def.getOffsetHeight());
    assertEquals(-16, def.getOffsetY());
  }

  @Test public void capturesAnAnimatedDoorThenRemovesItsOldModel() {
    int sx = 20, sy = 21, wx = 3220, wy = 3221;
    LocalPoint point = new LocalPoint(sx * 128 + 64, sy * 128 + 64, 0);
    WorldPoint world = new WorldPoint(wx, wy, 0);
    AtomicInteger frame = new AtomicInteger(1);
    AtomicReference<WallObject> wall = new AtomicReference<>();
    var changed = stub(ObjectComposition.class, Map.of("getId", () -> 201));
    var animation = stub(Animation.class, Map.of("getId", () -> 32));
    var dynamic = stub(DynamicObject.class, Map.of("getRecordedObjectComposition", () -> changed,
        "getAnimation", () -> animation, "getAnimFrame", frame::get));
    WallObject closed = stub(WallObject.class, Map.of("getId", () -> 200, "getConfig", () -> 64,
        "getRenderable1", () -> dynamic, "getWorldLocation", () -> world, "getLocalLocation", () -> point,
        "getZ", () -> -176));
    wall.set(closed);
    Tile[][][] tiles = new Tile[1][32][32];
    tiles[0][sx][sy] = stub(Tile.class, Map.of("getWallObject", wall::get));
    Scene scene = stub(Scene.class, Map.of("getTiles", () -> tiles));
    WorldView view = stub(WorldView.class, Map.of("getScene", () -> scene, "getBaseX", () -> 3200,
        "getBaseY", () -> 3200));
    Client client = stub(Client.class, Map.of());

    ReplayObjectsCapture capture = new ReplayObjectsCapture();
    Prop first = capture.sample(client, view, point, 0, world).get(0);
    assertEquals(new PropKey(wx, wy, 200, 0), first.key);
    assertEquals(201, first.model);
    assertEquals(32, first.sequence);
    assertEquals(1, first.frame);
    assertEquals(176, first.height);
    assertEquals(512, first.yaw);
    frame.set(2);
    assertEquals(2, capture.sample(client, view, point, 0, world).get(0).frame);

    wall.set(null);
    capture.changed(closed);
    assertEquals(List.of(Prop.absent(first.key)), capture.sample(client, view, point, 0, world));
  }

  @Test public void detectsSilentAnimationChangesAndReusesUnchangedProps() {
    WorldPoint world = new WorldPoint(3220, 3221, 0);
    LocalPoint point = new LocalPoint(20 * 128 + 64, 21 * 128 + 64, 0);
    AtomicInteger reads = new AtomicInteger(), frame = new AtomicInteger(1);
    var animation = stub(Animation.class, Map.of("getId", () -> 32));
    var dynamic = stub(DynamicObject.class, Map.of("getAnimation", () -> animation, "getAnimFrame", frame::get));
    var model = new AtomicReference<Renderable>(stub(Model.class, Map.of()));
    var tiles = new Tile[1][48][48];
    for (int i = 0; i < 2; i++) {
      int id = i;
      var wall = stub(WallObject.class, Map.of("getId", () -> 200 + id, "getConfig", () -> 0,
          "getLocalLocation", () -> point, "getZ", () -> -176, "getRenderable1", () -> {
            reads.incrementAndGet();
            return id == 0 ? dynamic : model.get();
          }));
      tiles[0][20 + i][21] = stub(Tile.class, Map.of("getWallObject", () -> wall));
    }
    var scene = stub(Scene.class, Map.of("getTiles", () -> tiles));
    var view = stub(WorldView.class, Map.of("getScene", () -> scene, "getBaseX", () -> 3200,
        "getBaseY", () -> 3200));
    var client = stub(Client.class, Map.of());
    var capture = new ReplayObjectsCapture();
    var initial = capture.sample(client, view, point, 0, world);
    assertEquals(1, initial.size());
    reads.set(0);
    assertSame(initial, capture.sample(client, view, point, 0, world));
    assertEquals(2, reads.get());

    model.set(dynamic); // no spawn or change event
    var both = capture.sample(client, view, point, 0, world);
    assertEquals(2, both.size());
    assertSame(initial.get(0), both.get(0));
    reads.set(0);
    assertSame(both, capture.sample(client, view, point, 0, world));
    assertEquals(2, reads.get());
    frame.set(8);
    var moved = capture.sample(client, view, point, 0, world);
    assertEquals(8, moved.get(1).frame);
    assertEquals(1, both.get(1).frame);
    model.set(null);
    var removed = capture.sample(client, view, point, 0, world);
    assertSame(moved.get(0), removed.get(0));
    assertEquals(Prop.absent(moved.get(1).key), removed.get(1));
    assertSame(removed, capture.sample(client, view, point, 0, world));
    capture.reset();
    assertEquals(1, capture.sample(client, view, point, 0, world).size());
  }

  @Test public void changingOneWallDoesNotReadUnchangedTiles() {
    WorldPoint world = new WorldPoint(3220, 3221, 0);
    LocalPoint point = new LocalPoint(20 * 128 + 64, 21 * 128 + 64, 0);
    AtomicInteger reads = new AtomicInteger();
    AtomicReference<WallObject> wall = new AtomicReference<>();
    WallObject closed = stub(WallObject.class, Map.of("getId", () -> 200, "getConfig", () -> 0,
        "getWorldLocation", () -> world, "getLocalLocation", () -> point));
    wall.set(closed);
    Tile[][][] tiles = new Tile[1][48][48];
    Tile other = stub(Tile.class, Map.of("getWallObject", () -> { reads.incrementAndGet(); return null; }));
    for (Tile[] row : tiles[0]) Arrays.fill(row, other);
    tiles[0][20][21] = stub(Tile.class, Map.of("getWallObject", wall::get));
    Scene scene = stub(Scene.class, Map.of("getTiles", () -> tiles));
    WorldView view = stub(WorldView.class, Map.of("getScene", () -> scene, "getBaseX", () -> 3200,
        "getBaseY", () -> 3200));
    Client client = stub(Client.class, Map.of());
    ReplayObjectsCapture capture = new ReplayObjectsCapture();
    assertTrue(capture.sample(client, view, point, 0, world).isEmpty());
    assertTrue(reads.get() > 0);
    reads.set(0);
    wall.set(null);
    capture.changed(closed);
    capture.changed(closed);
    PropKey old = new PropKey(3220, 3221, 200, 0);
    assertEquals(List.of(Prop.absent(old)), capture.sample(client, view, point, 0, world));
    assertEquals(0, reads.get());
    capture.reset();
    assertTrue(capture.sample(client, view, point, 0, world).isEmpty());
    assertTrue(reads.get() > 0);
  }

  @Test public void roundTripsAPlatformAnimationAndKeepsMissingObjectsOutOfTheAssetRequest() throws IOException {
    ReplayClip clip = ReplayFixture.clip(243);
    clip.localMotion = true;
    var key = new PropKey(3225, 3218, 200, 10);
    var staticKey = new PropKey(3226, 3218, 300, 22);
    var stable = new Prop(staticKey, 300, 3226 * 128 + 64, 3218 * 128 + 64, 160, 0, -1, 0);
    var raised = new Prop(key, 201, 3225 * 128 + 64, 3218 * 128 + 64, 176, 512, 32, 4);
    clip.arena.observe(2800, new Snapshot(List.of(), List.of(), List.of(), List.of(raised, stable)));
    clip.arena.observe(2840, new Snapshot(List.of(), List.of(), List.of(), List.of(Prop.absent(key), stable)));

    byte[] data = ReplayCodec.encode(clip);
    ReplayClip decoded = ReplayCodec.decode(data);
    assertArrayEquals(data, ReplayCodec.encode(decoded));
    assertFalse(ReplayCodec.validRelayPayload(decoded));
    assertEquals(List.of(raised, stable), decoded.arena.frames.get(0).snapshot.props);
    assertEquals(List.of(Prop.absent(key), stable), decoded.arena.frames.get(1).snapshot.props);
    CacheRequest cache = new ReplayScene(decoded).assets();
    assertEquals(2, cache.props.length);
    assertTrue(Arrays.stream(cache.props).anyMatch(p -> p.object == 201 && p.type == 10
        && p.sequence == 32 && p.frame == 4));
  }

  @Test public void selectsTheActualNpcPhaseAndCopiesOnlyTheOverriddenHandSlots() {
    var base = stub(NPCComposition.class, Map.of("getConfigs", () -> new int[] {9021, 9022}));
    var phase = stub(NPCComposition.class, Map.of("getId", () -> 9022));
    var npc = stub(NPC.class, Map.of("getComposition", () -> base, "getTransformedComposition", () -> phase));
    assertEquals(9022, KillCamRuntime.resolvedNpcModel(npc));
    assertEquals(-1, KillCamRuntime.resolvedNpcModel(stub(NPC.class, Map.of("getComposition", () -> base))));

    CacheRequest.Look look = ReplayFixture.sample(0, 243).look;
    int shield = KitType.SHIELD.getIndex(), weapon = KitType.WEAPON.getIndex();
    short[] dye = {45};
    look.dyes[weapon] = dye;
    look.textures[weapon] = new short[] {12};
    int originalWeapon = look.slots[weapon];
    int animatedWeapon = PlayerComposition.ITEM_OFFSET + 4151;
    CacheRequest.Look attack = look.withHandItems(-512, 4151);
    assertEquals(0, attack.slots[shield]);
    assertEquals(animatedWeapon, attack.slots[weapon]);
    assertSame(dye, look.dyes[weapon]);
    assertEquals(originalWeapon, look.slots[weapon]);
    assertNull(attack.dyes[weapon]);
    assertNull(attack.textures[weapon]);
    assertSame(look, look.withHandItems(-1, -1));
  }

  private static <T> T stub(Class<T> type, Map<String, Supplier<?>> handlers) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
      Supplier<?> handler = handlers.get(method.getName());
      return handler == null ? null : handler.get();
    }));
  }
}
