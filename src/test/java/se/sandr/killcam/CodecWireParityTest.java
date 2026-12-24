package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.util.zip.DeflaterOutputStream;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.ObjectID;
import org.junit.Test;

/** Deterministic fixtures shared by the old and new codec, without a game login or a relay. */
public class CodecWireParityTest {
  static Map<String, byte[]> fixtures() throws Exception {
    Map<String, byte[]> result = new LinkedHashMap<>();
    for (ReplayDemo demo : ReplayDemo.values()) result.put("demo-" + demo.name(), ReplayCodec.encode(demo.load(243)));
    ReplayClip legacy = ReplayFixture.clip(243);
    result.put("legacy-10-4", ReplayCodec.encode(legacy));
    result.put("legacy-7-7", ReplayCodec.encode(ReplayCodec.previousWindow(legacy)));
    result.put("legacy-pvp", ReplayCodec.encodeForRelay(ReplayFixture.multiPvpClip(243), true, ReplayCodec.LEGACY_RELAY_LIMIT));
    result.put("legacy-pk", ReplayCodec.encodeForRelay(ReplayFixture.pkClip(243), true, ReplayCodec.STANDARD_LIMIT));
    ReplayClip rich = ReplayItemsTest.recorded();
    rich.rich = rich.localMotion = true;
    var floor = new ReplayArena.Floor(3222, 3218, ObjectID.PRIF_GAUNTLET_FLOOR_TILE_01_WARNING, 10, 512);
    var tornado = new ReplayArena.Tornado(7, NpcID.CRYSTAL_HUNLLEF_CRYSTALS, 3223 * 128, 3218 * 128, 1024, -1, 0);
    var impact = new ReplayArena.Impact(156, 3225 * 128, 3220 * 128, -128, 2);
    var key = new ReplayArena.PropKey(3221, 3218, 200, 10);
    var prop = new ReplayArena.Prop(key, 201, 3221 * 128 + 64, 3218 * 128 + 64, 123, 0, 819, 3);
    rich.arena.observe(0, new ReplayArena.Snapshot(List.of(floor), List.of(tornado), List.of(impact), List.of(prop)));
    rich.arena.observe(100, new ReplayArena.Snapshot(List.of(floor), List.of(), List.of(impact), List.of(prop)));
    rich.arena.observe(200, new ReplayArena.Snapshot(List.of(), List.of(), List.of(), List.of(ReplayArena.Prop.absent(key), prop)));
    rich.arena.observe(300, ReplayArena.Snapshot.EMPTY);
    rich.looks.get(0).dyes[0] = new short[] {Short.MIN_VALUE, Short.MAX_VALUE};
    rich.looks.get(0).textures[0] = new short[] {-1, 0};
    for (var frame : rich.frames) frame.state.actor.motion = new KillCamRuntime.MotionData(frame.time & 127, 127, -1, 0, true);
    result.put("rich-arena-local", ReplayCodec.encodePrivate(rich));
    result.put("rich-arena-public", ReplayCodec.encodeForRelay(rich, true, ReplayCodec.STANDARD_LIMIT, true));
    ReplayClip battle = BattleFixture.record(700);
    result.put("dense-local", ReplayCodec.encodePrivate(battle));
    var fighters = ReplayCodec.pvpFighters(battle);
    var names = ReplayNames.fighters(battle, fighters);
    var details = new ReplayDetails(battle, names);
    byte[] events = ReplayCodec.encodeRich(battle, fighters, ReplayCodec.LIMIT - names.bytes(), details);
    result.put("dense-shared-80k", details.wrap(names.share(events, ReplayCodec.LIMIT), true, ReplayCodec.LIMIT));
    return result;
  }

  // SHA-256 of the uncompressed base tags/events from approved 5dd486c's release JAR.
  // Compare before compression: zlib library versions may legally pack identical bytes differently.
  private static final Map<String, String> V2 = Map.ofEntries(
      Map.entry("demo-DOOM", "LhCQoBxAuOj34dVoJTIcFbw1OCIZ4KQvEPcE7X5ibaw="),
      Map.entry("demo-GAUNTLET", "Dk3m0w3QXWz3aUHB2h1qLjaH6SrSyaKrrBgZUTXB2FI="),
      Map.entry("demo-OBOR", "TLr9A+62B5vOJ4rNrUfAZgLP9x7FO1CnwifCGsk4Thk="),
      Map.entry("dense-local", "itjWbN405DyqhH9OucgbNabEjtXlTTtSqLcs6nRcans="),
      Map.entry("dense-shared-80k", "N2QdtyVrCU4Yyzv8xevblAM24saCKVTgJs/5a3Tyo34="),
      Map.entry("legacy-10-4", "NW0B+ypE+5yslC7K4vkjcODCFqnni2J905NoOzQUKFQ="),
      Map.entry("legacy-7-7", "eLpYT1QVJ3CVEjJxD9fJ+ojFkMEiCvTlYqtBBBBU4L0="),
      Map.entry("legacy-pk", "hiQzwqwizDOWr4VKWOVvWtxG5/uomLg7XDNFQaxFzLE="),
      Map.entry("legacy-pvp", "QGuFuCOpLsooTyj+njFffnMVGhbQxkvqiju5HznwX+o="),
      Map.entry("rich-arena-local", "dzj9x/HNNm3h8PcCa6N8FGXJOX5a+iAsyl0G1RpWI90="),
      Map.entry("rich-arena-public", "H8L2omtJPUOCUafw2zTidMuhf+TOKVEJpSeUzRIUZy8="));

  @Test public void exactV2EventSchemaAcrossLegacyDemosDenseFightsAndArena() throws Exception {
    var fixtures = fixtures();
    assertEquals(V2.keySet(), fixtures.keySet());
    for (var entry : fixtures.entrySet()) {
      var wire = entry.getValue();
      assertNotNull(ReplayCodec.decode(wire));
      byte[] base = ReplayDetails.inner(wire);
      if (base[0] == ReplayNames.PRIVATE || base[0] == ReplayNames.SHARED) {
        int offset = 2;
        for (int i = 0; i < (base[1] & 255); i++) offset += 3 + (base[offset + 2] & 255);
        base = Arrays.copyOfRange(base, offset, base.length);
      }
      base = ReplayCodec.withoutItems(base);
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      digest.update(base[0]);
      Inflater inflater = new Inflater(true);
      try (var stream = new InflaterInputStream(new ByteArrayInputStream(base, 1, base.length - 1), inflater)) {
        digest.update(stream.readAllBytes());
      } finally { inflater.end(); }
      assertEquals(entry.getKey(), V2.get(entry.getKey()), Base64.getEncoder().encodeToString(digest.digest()));
    }
  }

  @Test public void sharedUnsignedAndCompressionPrimitivesKeepStrictBounds() throws Exception {
    var encoded = new ByteArrayOutputStream();
    long[] values = {0, 127, 128, 65535, 0xffffffffL, Long.MAX_VALUE};
    for (long value : values) ReplayCodec.writeUnsigned(encoded, value);
    var input = new ByteArrayInputStream(encoded.toByteArray());
    for (long value : values) assertEquals(value, ReplayCodec.readUnsigned(input::read, 63));
    assertThrows(IOException.class, () -> ReplayCodec.readUnsigned(input::read, 63));
    byte[] tooBig = {(byte)128, (byte)128, (byte)128, (byte)128, 16};
    assertThrows(IOException.class, () -> ReplayCodec.readUnsigned(new ByteArrayInputStream(tooBig)::read, 32));
    byte[] data = {1, 2, 3};
    var zipped = new ByteArrayOutputStream();
    try (var out = new DeflaterOutputStream(zipped)) { out.write(data); }
    byte[] zip = zipped.toByteArray();
    var decoded = ReplayCodec.inflate(zip, 0, zip.length, data.length, false);
    assertArrayEquals(data, Arrays.copyOf(decoded.array(), decoded.remaining()));
    assertThrows(IOException.class, () -> ReplayCodec.inflate(zip, 0, zip.length, 2, false));
    byte[] trailing = Arrays.copyOf(zip, zip.length + 1);
    assertThrows(IOException.class, () -> ReplayCodec.inflate(trailing, 0, trailing.length, data.length, false));
    assertThrows(IOException.class, () -> ReplayCodec.inflate(zip, 0, zip.length - 1, data.length, false));
  }

  public static void main(String[] args) throws Exception {
    Path output = Path.of(args[0]);
    Files.createDirectories(output);
    for (var entry : fixtures().entrySet()) {
      Files.write(output.resolve(entry.getKey() + ".hcw"), entry.getValue());
      System.out.println(entry.getKey() + " " + entry.getValue().length);
    }
  }
}
