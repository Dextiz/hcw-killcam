package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.*;
import java.util.Arrays;
import java.awt.Color;
import java.awt.image.BufferedImage;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.SpriteID;
import org.junit.Test;

public class ReplayPrayerTimelineTest {
  private static int[] vitals(int prayer, int mask) {
    return new int[]{42,50,prayer,80,9000,500,0,0,mask,0,0,-1,-1,0,0,0};
  }

  private static ReplayClip shared(ReplayClip local) throws Exception {
    RealViewPacket packet = RealViewPacket.received(ReplayPairTest.packet(local));
    assertNotNull(packet.companion);
    ReplayClip c = ReplayArchiveClient.decodePublic(packet);
    c.pov = PovTrack.playable(packet.companion, packet.base);
    c.fromRelay=true;
    return c;
  }

  private static void row(PovTrack p, int channel, int t, int... data) {
    p.rows(channel).add(new Row(t, data));
  }

  private static BufferedImage fixed(ReplayClip c, int time) {
    PovHud h = new PovHud(c.pov, c.levels, c.name, new PovCursor(0));
    h.roster(c);
    return fixed(h,time);
  }

  private static BufferedImage fixed(PovHud h,int time) {
    var im = new BufferedImage(765,503,BufferedImage.TYPE_INT_RGB);
    h.composeFixed(im, new BufferedImage(512,334,1), null, time);
    return im;
  }

  private static int[] crop(BufferedImage img, int x, int y, int w, int h) {
    return img.getRGB(x,y,w,h,null,0,w);
  }

  @Test public void filteredPrayerMaskNeverBecomesEvidenceOfAnInactivePrayer() throws Exception {
    for (int on : new int[]{SpriteID.Prayeron.PIETY, SpriteID.Prayeron.ZEAL}) {
      var c = ReplayPairTest.recording(false);
      var p = c.pov;
      int mask = 1 << PovLabels.prayer(on);
      assertEquals(on == SpriteID.Prayeron.ZEAL ? 31 : 27, PovLabels.prayer(on));
      int glow = SpriteID.Prayerglow.ACTIVATED;
      row(p,PANEL,0,InterfaceID.PRAYERBOOK,547,205,190,261,0);
      row(p,ICONS,0,on,620,242,30,30,11);
      row(p,VITAL,0,vitals(49,0));
      row(p,VITAL,100,vitals(49,mask));
      row(p,TOOLTIP,100,InterfaceID.PRAYERBOOK,11,on,550,392,180,48,0);
      row(p,ICONS,200,glow,618,240,34,34,11,on,620,242,30,30,11);
      row(p,ICONS,300,on,620,242,30,30,11);
      row(p,VITAL,300,vitals(48,0));
      byte[] base={4,2};
      c.pov=PovTrack.playable(p.encode(base),base);
      var s = shared(c);
      assertEquals(mask,c.pov.at(VITAL,150)[8]);
      assertEquals(0,s.pov.at(VITAL,150)[8]);
      assertEquals(glow,s.pov.at(ICONS,250)[0]);
      int[] blank=crop(fixed(c,50),620,242,30,30);
      int[] local=crop(fixed(c,150),620,242,30,30);
      assertFalse(Arrays.equals(blank,local));
      assertArrayEquals(blank,crop(fixed(s,150),620,242,30,30));
      assertArrayEquals(local,crop(fixed(s,250),620,242,30,30));
      assertArrayEquals(blank,crop(fixed(s,350),620,242,30,30));
      assertArrayEquals(local,crop(fixed(s,250),620,242,30,30));
      assertTrue(PovDetailsTest.has(fixed(c,150),Color.GREEN.getRGB(),550,412,180,20));
      assertFalse(PovDetailsTest.has(fixed(s,150),Color.GREEN.getRGB(),550,412,180,20));
      assertFalse(PovDetailsTest.has(fixed(s,150),Color.WHITE.getRGB(),550,412,180,20));
      assertTrue(PovDetailsTest.has(fixed(c,350),Color.WHITE.getRGB(),550,412,180,20));
      assertTrue(PovDetailsTest.has(fixed(s,250),Color.GREEN.getRGB(),550,412,180,20));
    }
  }

  @Test public void latestRecordedPrayerIsShownInTheOrbAndSkillsAfterSeeking() throws Exception {
    for (boolean pk : new boolean[]{true,false}) {
      var c=ReplayPairTest.recording(pk);
      var old=Replay12Test.stats(42,80,1890);
      old.levels[2]=50;
      old.levels[25]=49;
      var next=Replay12Test.stats(42,98,1890);
      next.levels[2]=50;
      next.levels[25]=60;
      c.levels.observe(0,old);
      c.levels.observe(3000,next);
      row(c.pov,PANEL,0,InterfaceID.STATS,547,205,190,261,0);
      row(c.pov,VITAL,0,vitals(49,0));
      row(c.pov,VITAL,2920,vitals(60,0));
      for (ReplayClip sample : new ReplayClip[]{c,shared(c)}) {
        for(int t : new int[]{2900,2940,3010,2940}) {
          var frame=sample.pov.sample(t);
          frame.syncHealth(sample);
          assertEquals(t<2920 ? 49 : 60, PovStatus.value(frame.at(VITAL),1));
          assertEquals(t<2920 ? 49 : 60,sample.displayLevels(t).current(12));
          assertEquals(t<3000 ? 80 : 98,sample.displayLevels(t).current(0));
          assertEquals(80,sample.displayLevels(t).base(0));
        }
        var a=fixed(sample,2900); var b=fixed(sample,2940); var d=fixed(sample,3010);
        assertFalse(Arrays.equals(crop(a,516,75,56,30),crop(b,516,75,56,30)));
        assertFalse(Arrays.equals(crop(a,548,324,60,30),crop(b,548,324,60,30)));
        assertArrayEquals(crop(b,548,324,60,30),crop(d,548,324,60,30));
        assertEquals(49,sample.levels.at(2940).current(12));
      }
    }
  }

  @Test public void newerSkillsOverrideOldOrInvalidOrbValuesWithoutChangingRawSamples() {
    var c = ReplayPairTest.recording(true);
    var stats = Replay12Test.stats(42, 80, 1890);
    stats.levels[24] = 81;
    stats.levels[25] = 82;
    c.levels.observe(1000, stats);
    row(c.pov, VITAL, 0, vitals(60, 0));
    row(c.pov, VITAL, 1050, vitals(-1, 0));
    row(c.pov, VITAL, 1200, vitals(0, 0));
    row(c.pov, VITAL, 1300, PovTrack.NONE);
    for (int time : new int[]{1000, 1050, 1200, 1000}) {
      var sample = c.pov.sample(time);
      sample.syncHealth(c);
      int current = time == 1200 ? 0 : 82, base = time == 1200 ? 80 : 81;
      assertEquals(current, sample.at(VITAL)[2]);
      assertEquals(base, sample.at(VITAL)[3]);
      assertEquals(current, c.displayLevels(time).current(12));
      assertEquals(base, c.displayLevels(time).base(12));
    }
    assertEquals(60, c.pov.at(VITAL, 1000)[2]);
    assertEquals(-1, c.pov.at(VITAL, 1050)[2]);
    assertNull(c.displayLevels(900));
    var missing = c.pov.sample(1300);
    missing.syncHealth(c);
    assertEquals(0, missing.at(VITAL).length);
  }
}
