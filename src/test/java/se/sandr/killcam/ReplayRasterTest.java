package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.Rasterizer.*;

import org.junit.Test;

public class ReplayRasterTest {
  @Test public void singleNearbyNpcKeepsShortAttackBetweenRegularSamples() {
    var rows = new java.util.ArrayDeque<KillCamRuntime.Sample>();
    for (int dt : new int[]{0, 40, 100}) {
      var row = ReplayFixture.sample(ReplayFixture.DEATH + dt, 243);
      var actor = new KillCamRuntime.ActorData();
      actor.seq = dt == 40 ? 390 : 819;
      row.crowd = new Crowd.Observation[]{new Crowd.Observation(9, 260, null, actor, null, row.time)};
      rows.add(row);
    }
    var marker = rows.getFirst();
    var clip = new ReplayClip(marker, null, 0);
    clip.record(rows, marker);
    assertEquals(3, clip.crowd.frames.size());
    assertEquals(390, clip.crowd.frames.get(1).members[0].actor.seq);
  }

  @Test public void tileOnlyWalkCrossesBetweenSamplesAndStopsAtTeleports() {
    var a = new KillCamRuntime.ActorData();
    var b = a.copy();
    b.x = 1;
    var start = new ReplayScene.Tile(a, 42, 0, null);
    start.last = 500;
    var end = new ReplayScene.Tile(b, 42, 600, start);
    end.last = 1300;
    assertEquals(.25f, start.progress(390), .001f);
    assertEquals(.5f, start.progress(550), .001f);
    assertEquals(1f, start.progress(1100), 0);
    var jump = b.copy();
    jump.x += 8;
    assertNull(new ReplayScene.Tile(jump, 42, 1400, end).before);
    assertNull(end.after);
  }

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
    var raster = new Rasterizer(4, null, null);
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
