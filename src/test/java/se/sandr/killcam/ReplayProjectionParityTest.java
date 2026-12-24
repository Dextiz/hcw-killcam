package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import org.junit.Test;

/** Extra legacy-bridge vectors for the four public projection modes. */
public class ReplayProjectionParityTest {
  static Map<String, byte[]> variants() throws Exception {
    var result = new LinkedHashMap<String, byte[]>();
    byte[] dense = CodecWireParityTest.fixtures().get("dense-shared-80k");
    ReplayClip full = ReplayCodec.decode(dense);
    byte[] standard = ReplayCodec.standardCopy(full);
    result.put("standard-20k", standard);
    result.put("standard-8k", ReplayCodec.standardCopy(full, ReplayCodec.LEGACY_RELAY_LIMIT));
    result.put("legacy-8k", ReplayCodec.legacyCopy(full, ReplayCodec.LEGACY_RELAY_LIMIT));
    byte[] oldWindow = ReplayCodec.previousTrack(standard);
    result.put("previous-window", oldWindow);
    byte[] inner = ReplayNames.withoutNames(ReplayDetails.inner(standard));
    result.put("retry-8k", ReplayCodec.reduceUpload(inner, Math.min(ReplayCodec.LEGACY_RELAY_LIMIT, inner.length - 1)));
    result.put("adapt-legacy", ReplayCodec.adaptUpload(oldWindow, ReplayCodec.LEGACY_RELAY_LIMIT, false, true, true));
    return result;
  }

  // Raw event hashes from the approved immutable 2.0 JAR; compression implementations
  // can differ across JDKs even though event bytes are the same.
  private static final Map<String, String> V2 = Map.of(
      "adapt-legacy", "erWyz3X1mG/P8HuH3Obj3jL+LMl+h+XGvOZ5xZiGCaM=",
      "legacy-8k", "erWyz3X1mG/P8HuH3Obj3jL+LMl+h+XGvOZ5xZiGCaM=",
      "previous-window", "SIYjVQ+JEGfakqeAV9+jIlQqSLG0J208Eio4iTmwjfk=",
      "retry-8k", "pMhmxfYEJGSrfkbBglxLW1XcWJirAj8+lsbR8Eikzso=",
      "standard-20k", "pMhmxfYEJGSrfkbBglxLW1XcWJirAj8+lsbR8Eikzso=",
      "standard-8k", "Bk1DP8NPJM/VCfvfh8AaCrov7L5GpnQElE39bsaM0pk=");

  private static String rawHash(byte[] wire) throws Exception {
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
    return Base64.getEncoder().encodeToString(digest.digest());
  }

  @Test public void allProjectionModesStayReadableAndWithinNegotiatedBudget() throws Exception {
    for (var entry : variants().entrySet()) {
      var wire = entry.getValue();
      assertNotNull(entry.getKey(), wire);
      assertTrue(entry.getKey(), wire.length <= (entry.getKey().endsWith("20k") || entry.getKey().equals("previous-window")
          ? ReplayCodec.STANDARD_LIMIT : ReplayCodec.LEGACY_RELAY_LIMIT));
      assertNotNull(entry.getKey(), ReplayCodec.decode(wire));
      assertEquals(entry.getKey(), V2.get(entry.getKey()), rawHash(wire));
    }
  }

  public static void main(String[] args) throws Exception {
    Path output = Path.of(args[0]);
    Files.createDirectories(output);
    for (var entry : variants().entrySet()) {
      Files.write(output.resolve(entry.getKey() + ".hcw"), entry.getValue());
      System.out.println(entry.getKey() + " " + entry.getValue().length);
    }
  }
}
