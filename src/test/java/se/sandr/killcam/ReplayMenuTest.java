package se.sandr.killcam;

import java.awt.Color;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class ReplayMenuTest {
  @Test public void bundledBossHasOneExamineEntry() throws Exception {
    for (ReplayDemo demo : new ReplayDemo[]{ReplayDemo.GAUNTLET, ReplayDemo.DOOM}) {
      assertEquals(demo.name(), 1, npcEntries(demo.load(243), 7300));
    }
  }

  @Test public void distinctNpcsWithTheSameModelAndTileRemainInspectable() {
    ReplayClip clip = ReplayFixture.clip(243);
    for (var frame : clip.frames) {
      var npc = frame.state.npc;
      if (npc == null) continue;
      npc.crowdKey = 7;
      clip.crowd.addVisibleFrame(frame.time, java.util.List.of(new ReplayCrowd.Member(8, npc.id, npc.actor)));
    }
    assertEquals(2, npcEntries(clip, 7300));
  }

  private static long npcEntries(ReplayClip clip, int time) {
    var scene = new ReplayScene(clip);
    scene.assets();
    int model = clip.frames.get(clip.frameAt(time)).state.npc.id;
    scene.npcOptions = Map.of(model, new ReplayMenu.Npc("Target", 100));
    var raster = new ReplayRaster();
    scene.renderPixels(raster, 1, time, new ReplayPlayback(clip, 0));
    var targets = raster.targets;
    for (int i = 0; i < targets.width * targets.height; i++) {
      if (targets.pixels[i] == 0) continue;
      var menu = targets.menu(i % targets.width, i / targets.width, targets.width, targets.height, clip.name, 126, null);
      long matches = menu.rows.stream().filter(row -> row.target.equals(" Target")).count();
      if (matches > 0) return matches;
    }
    return 0;
  }

  @Test public void showsOneExaminePerActorInHitOrderAndNeverInventsPlayerLevels() {
    ReplayTargets targets = new ReplayTargets();
    targets.npcs = Map.of(14707, new ReplayMenu.Npc("Doom of Mokhaiotl",558));
    targets.actor(14707, null, 15, 20);
    targets.actor(-1, "Dextiz", 15, 20);
    targets.actor(-3, "Guest", 15, 20);
    targets.actor(-2, null, 15, 20);
    targets.actor(20, "Other tile", 16, 20);
    targets.pixels[0] = 2;
    ReplayMenu menu = targets.menu(0,0,708,408,"Dextiz",126,null);
    targets.clear();
    assertEquals(4, menu.rows.size());
    assertEquals(" Dextiz", menu.rows.get(0).target);
    assertEquals("  (level-126)", menu.rows.get(0).suffix);
    assertEquals(Color.WHITE, menu.rows.get(0).targetColor);
    assertEquals(" Doom of Mokhaiotl", menu.rows.get(1).target);
    assertEquals("  (level-558)", menu.rows.get(1).suffix);
    assertEquals(Color.YELLOW, menu.rows.get(1).targetColor);
    assertEquals(Color.RED, menu.rows.get(1).levelColor);
    assertEquals(" Guest", menu.rows.get(2).target);
    assertEquals("", menu.rows.get(2).suffix);
    assertEquals(" Player", menu.rows.get(3).target);
    assertEquals("", menu.rows.get(3).suffix);
    assertNull(targets.menu(0,0,708,408,"Dextiz",126,null));
  }

  @Test public void combatLevelsStayOnTheRightPlayerAfterSavingAndSeeking() throws Exception {
    ReplayClip clip = ReplayFixture.multiPvpClip(243);
    clip.rich = clip.localMotion = true;
    for (int i=0;i<10;i++) clip.names.remember(25+i, i==0 ? "THE_CREATIVO" : "Fighter "+i, 115+i);
    byte[] data = ReplayCodec.encodePrivate(clip);
    var restored = ReplayCodec.decode(data);
    assertEquals(115, restored.names.combat(25));
    assertEquals(124, restored.names.combat(34));
    var old = ReplayCodec.decode(ReplayDetails.inner(data));
    assertEquals(0,old.names.combat(25));
    assertEquals("THE_CREATIVO",old.names.get(25));
    var r = new ReplayRaster();
    var scene = new ReplayScene(restored);
    scene.assets();
    var playback = new ReplayPlayback(restored,0);
    java.util.Set<String> seen = new java.util.HashSet<>();
    for (int t : new int[]{7000,12500,3000,0,7000}) {
      scene.renderPixels(r,1,t,playback);
      boolean[] checked = new boolean[256];
      for (int i=0;i<r.targets.pixels.length;i++) {
        int key=r.targets.pixels[i]&255;
        if (key==0 || checked[key]) continue;
        checked[key]=true;
        var menu = r.targets.menu(i%708,i/708,708,408,clip.name,126,null);
        for (var row : menu.rows) {
          String name = row.target.strip();
          if (!name.startsWith("Fighter ") && !name.equals("THE_CREATIVO")) continue;
          int level = name.equals("THE_CREATIVO") ? 115 : 115+Integer.parseInt(name.substring(8));
          assertEquals("  (level-"+level+")",row.suffix);
          assertEquals(ReplayMenu.levelColor(126,level),row.levelColor);
          seen.add(name);
        }
      }
    }
    assertTrue(seen.contains("THE_CREATIVO"));
    assertEquals(10,seen.size());
    var damaged = data.clone();
    damaged[5] = (byte)127;
    assertThrows(java.io.IOException.class,()->ReplayCodec.decode(damaged));
  }

  @Test public void normalizedSpacesKeepTheRecordedLevelWithoutReassigningIt() {
    var names = new ReplayNames();
    names.remember(25, "Blue\u00a0Moon", 113);
    names.remember(26, "Red Moon");
    names.remember(26, "Blue\u00a0Moon", 126);
    assertEquals("Blue Moon", names.get(25));
    assertEquals(113, names.combat(25));
    assertEquals(0, names.combat(26));
    names.remember(26, "Red\u00a0Moon", 103);
    assertEquals(103, names.combat(26));
  }

  @Test public void namesRejectInvalidLevelsAndCannotChangeOwners() {
    var names = new ReplayNames();
    names.remember(1,"Player",1);
    names.remember(1,"Another",126);
    names.remember(1,"Player",127);
    assertEquals(0,names.combat(1));
    names.remember(1,"Player",3);
    assertEquals(3,names.combat(1));
  }

  @Test public void usesRecordedBaseSkillsForComparison() {
    byte[] levels = new byte[ReplayLevels.COUNT * 2];
    Arrays.fill(levels,(byte)1);
    levels[2] = 10;
    assertEquals(3, ReplayMenu.combat(new ReplayLevels.State(levels,33)));
    for (int i = 0; i < levels.length; i += 2) levels[i] = 99;
    assertEquals(126, ReplayMenu.combat(new ReplayLevels.State(levels,2376)));
    assertEquals(0, ReplayMenu.combat(null));
    assertEquals(Color.GREEN, ReplayMenu.levelColor(126, 116));
    assertEquals(Color.YELLOW, ReplayMenu.levelColor(126, 126));
    assertEquals(Color.RED, ReplayMenu.levelColor(126, 136));
  }

  @Test public void menuFitsTheCanvasAndOnlyTheHoveredVerbChangesColor() {
    var menu = new ReplayMenu(126,null);
    menu.add(14707, "Doom of Mokhaiotl",558);
    var image = new BufferedImage(354,204,BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    var bounds = new Rectangle();
    var canvas = new Rectangle(354,204);
    menu.paint(g,canvas,353,203,null,0,bounds);
    assertEquals(new Rectangle(86,167,268,37),bounds);
    assertEquals(0xff5d5447, image.getRGB(86,167));
    assertEquals(0xff000000, image.getRGB(87,168));
    assertEquals(0xff000000, image.getRGB(87,185));
    var normal = image.getRGB(89,186,52,15,null,0,52);
    var target = image.getRGB(146,186,204,15,null,0,204);
    assertTrue(Arrays.stream(normal).anyMatch(p -> p == Color.WHITE.getRGB()));
    menu.paint(g,canvas,353,203,new Point(95,192),0,bounds);
    var highlighted = image.getRGB(89,186,52,15,null,0,52);
    assertFalse(Arrays.stream(highlighted).anyMatch(p -> p == Color.WHITE.getRGB()));
    assertTrue(Arrays.stream(highlighted).anyMatch(p -> p == Color.YELLOW.getRGB()));
    assertArrayEquals(target,image.getRGB(146,186,204,15,null,0,204));
    g.dispose();
  }
}
