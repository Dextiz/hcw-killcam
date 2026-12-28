package se.sandr.killcam;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.runelite.api.Tile;
import org.junit.Test;

public class CaptureTilesTest {
  @Test public void fullAndDirtyTraversalKeepCoordinatesAndNullRemovals() {
    Tile[][] ragged = {new Tile[3], null, new Tile[1], new Tile[5]};
    List<String> full = new ArrayList<>(), dirty = new ArrayList<>();
    CaptureTiles.visit(ragged, -1, -1, 2, 1, 4, null,
        (x, y, tile) -> { assertNull(tile); full.add(x + "," + y); });
    assertEquals(List.of("0,0", "0,1", "2,0"), full);
    BitSet changes = new BitSet();
    changes.set(5);
    changes.set(9);
    changes.set(13);
    changes.set(14);
    CaptureTiles.visit(ragged, -1, -1, 2, 1, 4, changes,
        (x, y, tile) -> dirty.add(x + "," + y));
    assertEquals(List.of("0,0", "2,0"), dirty);
  }

  @Test public void missingSceneDoesNotVisitAnything() {
    assertNull(CaptureTiles.level(null, 0));
    CaptureTiles.visit(null, 0, 0, 255, 255, 256, null,
        (x, y, tile) -> fail("missing scene must not be sampled"));
  }
}
