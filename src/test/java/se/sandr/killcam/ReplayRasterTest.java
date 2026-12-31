package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayRaster.*;

import org.junit.Test;

public class ReplayRasterTest {
  @Test public void smoothingUsesAWholePoseAndRespectsActorGapsAndTheRuneLiteFilter() {
    var world = new ReplayScene.World(ReplayFixture.clip(243));
    var a = new SceneArt.Pose(1, 41, 819, 0, 5, 0);
    var b = new SceneArt.Pose(1, 41, 819, 1, 5, 0);
    world.observe(8, a, -1, 142);
    world.observe(8, a, 142, 260);
    world.observe(8, b, 260, 279);
    var span = world.transition(8, a, 210, seq -> true);
    assertEquals(142, span.start);
    assertEquals(279, span.last);
    assertSame(b, span.next);
    assertNull(world.transition(8, a, 210, seq -> seq != 819));
    assertNull(world.transition(8, a, 210, seq -> seq != 5));
    assertNull(world.transition(9, a, 210, seq -> true));
    world.observe(8, a, 305, 340);
    assertNull(world.transition(8, b, 300, seq -> true));
    world.observe(8, new SceneArt.Pose(1, 77, 819, 1, 5, 0), 340, 420);
    assertNull(world.transition(8, a, 380, seq -> true));
  }

  @Test public void visibleTilesSurviveDenseScenesAndLaterOpaqueGeometry() {
    var raster = new ReplayRaster(4, null, null);
    raster.size(2, 2, 2, false);
    raster.reset(0, 0, 0, 0, 0, 100);
    var a = new Vertex();
    var b = new Vertex();
    var c = new Vertex();
    a.screen(-100, 100, 100, 2, 2);
    b.screen(-100, -100, 100, 2, 2);
    c.screen(100, 100, 100, 2, 2);
    a.tint = b.tint = c.tint = 0x800000ff;
    for (int i = 0; i < 22000; i++) raster.triangle(a, b, c, 0, 1, null);
    a.tint = b.tint = c.tint = 0x80ff0000;
    a.z = b.z = c.z = 1f / 80;
    raster.triangle(a, b, c, 0, 2, null);
    a.z = b.z = c.z = 1f / 90;
    raster.triangle(a, b, c, 0xff00ff00, 3, null);
    raster.finish();
    assertEquals(blend(0xff00ff00, 0x80ff0000, 128), raster.rgb[0]);
    assertEquals(2, raster.targets.pixels[0]);
  }
}
