package se.sandr.killcam;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.Arrays;
import org.junit.Test;

public class ReplayInspectionTest {
  @Test public void delayedShareRestoresOpponentSlotsButDoesNotPublishBystanders() throws Exception {
    ReplayClip clip = ReplayFixture.densePvpClip(243);
    clip.rich = clip.localMotion = true;
    for (int i=0;i<10;i++) clip.names.remember(25+i,"Fighter "+i);
    clip.names.remember(99,"Observer");
    byte[] privateBytes=ReplayCodec.encodePrivate(clip);
    byte[] selected=SavedTracks.encode(clip,privateBytes);
    ReplayClip copy=ReplayCodec.decode(privateBytes);
    SavedTracks.restore(copy,privateBytes,selected);
    byte[] filtered=ReplayCodec.encodeForRelay(copy,true,ReplayCodec.LIMIT-152,true);
    byte[] named=ReplayNames.fighters(copy).share(filtered,ReplayCodec.LIMIT);
    assertArrayEquals(filtered,ReplayNames.withoutNames(named));
    ReplayClip received=ReplayCodec.decode(named);
    for(int i=0;i<10;i++) assertEquals("Fighter "+i, ReplayTargets.member(received,i));
    assertNull(received.sharedNames.get(99));
    assertThrows(IOException.class,()->ReplayNames.fighters(copy).share(filtered,filtered.length));
    byte[] wrong=named.clone();
    wrong[3]=11;
    assertThrows(IOException.class,()->ReplayCodec.decode(wrong));
    assertThrows(IOException.class,()->ReplayCodec.decode(clip.names.local(named)));
    assertThrows(IOException.class,()->ReplayNames.fighters(copy).share(privateBytes,ReplayCodec.LIMIT));
  }
  @Test public void actualRecorderSeparatesVisiblePlayersFromConfirmedCombatants() throws Exception {
    ReplayRecorder recorder = new ReplayRecorder();
    int death = ReplayFixture.DEATH;
    for (int time=0;time<=death+ReplayClip.AFTER;time+=100) {
      KillCamRuntime.Sample sample=ReplayFixture.sample(time,243);
      sample.rich=true;
      sample.crowd = new ReplayCrowd.Observation[]{
          new ReplayCrowd.Observation(850,-1,sample.look,sample.state.actor,null,time,"Oak Leaf",113)};
      recorder.sample(time,sample);
    }
    recorder.confirm(death+ReplayClip.AFTER+500,death);
    ReplayClip clip=recorder.finish(death+ReplayClip.AFTER+500);
    assertNotNull(clip);
    assertTrue(clip.combatants.isEmpty());
    ReplayClip restored=ReplayCodec.decode(ReplayCodec.encodePrivate(clip));
    assertEquals("Oak Leaf",restored.names.get(850));
    assertEquals(113,restored.names.combat(850));
    byte[] wire = ReplayCodec.encodeForRelay(clip,true,20480,true);
    ReplayClip shared = ReplayCodec.decode(wire);
    assertTrue(shared.names.empty());
    assertEquals(0,shared.sharedNames.combat(850));
    for (ReplayCrowd.Frame frame:shared.crowd.frames)
      for (ReplayCrowd.Member m:frame.members) assertTrue(m.model>=0);
  }
  @Test public void sceneKeepsNamesOnTheCorrectActorsThroughSeeking() throws Exception {
    ReplayClip raw = ReplayFixture.densePvpClip(243);
    for (int i=0;i<10;i++) raw.names.remember(25+i,"Fighter "+i);
    ReplayClip clip = ReplayCodec.decode(ReplayCodec.encodePrivate(raw));
    for (int i=0;i<10;i++)
      assertEquals("Fighter "+i, ReplayTargets.member(clip, clip.crowd.frames.get(0).members[i].key));
    ReplayScene scene = new ReplayScene(clip);
    scene.assets();
    ReplayRaster r = new ReplayRaster();
    ReplayPlayback playback = new ReplayPlayback(clip,0);
    java.util.Set<String> seen = new java.util.HashSet<>();
    for(int t : new int[]{3000,6100,1000,3000}) {
      scene.renderPixels(r,1,t,playback);
      boolean[] checked = new boolean[24];
      for (int i=0;i<r.targets.pixels.length;i++) {
        int target = r.targets.pixels[i] & 255;
        if (target == 0 || checked[target]) continue;
        checked[target] = true;
        var menu = r.targets.menu(i%708,i/708,708,408,clip.name,126,null);
        for (var row : menu.rows) if (java.awt.Color.WHITE.equals(row.targetColor)) seen.add(row.target.strip());
      }
    }
    System.out.println("Rendered labels: "+seen);
    assertTrue(seen.contains(clip.name));
    assertTrue(seen.stream().anyMatch(s->s.startsWith("Fighter")));
  }

  @Test public void privateNamesAreStoredOnceAndNeverReachRelay() throws Exception {
    ReplayClip clip = ReplayFixture.densePvpClip(243);
    clip.rich = clip.localMotion = true;
    clip.items = ReplayItemsTest.recorded().items;
    byte[] initial = ReplayCodec.encode(clip);
    byte[] publicBefore = ReplayCodec.encodeForRelay(clip, true, 20480, true);
    for (int i = 0; i < 10; i++) clip.names.remember(25 + i, "Fighter " + i);
    clip.names.remember(25, "Other");
    clip.names.remember(999, "<col=0>abc");
    byte[] stored = ReplayCodec.encodePrivate(clip);
    byte[] publicAfter = ReplayCodec.encodeForRelay(clip, true, 20480, true);
    System.out.printf("names=10 local=%d stored=%d extra=%d publicBefore=%d publicAfter=%d%n",
        initial.length, stored.length, stored.length - initial.length, publicBefore.length, publicAfter.length);
    assertArrayEquals(publicBefore, publicAfter);
    assertEquals(122, stored.length - initial.length);
    ReplayClip local = ReplayCodec.decode(stored);
    assertNotNull(local.items);
    assertEquals("Fighter 0", ReplayTargets.member(local, 25));
    assertEquals("Fighter 9", ReplayTargets.member(local, 34));
    assertNull(ReplayTargets.member(local, 999));
    assertFalse(ReplayCodec.validRelayPayload(local));
    assertTrue(ReplayCodec.validRelayPayload(ReplayCodec.decode(publicAfter)));
    assertTrue(ReplayCodec.decode(publicAfter).names.empty());
    assertTrue(ReplayCodec.decode(initial).names.empty());
    assertThrows(IOException.class, () -> ReplayCodec.decode(Arrays.copyOf(stored, 20)));
    assertThrows(IOException.class, () -> ReplayCodec.decode(clip.names.local(stored)));
    assertThrows(IOException.class, () -> ReplayCodec.decode(clip.names.local(publicAfter)));
  }

  @Test public void capAndInvalidNamesNeverPreventPlayback() {
    ReplayNames names = new ReplayNames();
    names.remember(0,"#bad");
    names.remember(0,"Too Long Here");
    names.remember(0,"   ");
    assertTrue(names.empty());
    for (int i = 0; i < 100; i++) names.remember(i, "MaxName00000");
    byte[] sample = {15, 20};
    assertEquals(2 + 64 * 15, names.local(sample).length - sample.length);
    byte[] big = new byte[ReplayCodec.LOCAL_LIMIT];
    assertSame(big, names.local(big));
    assertNull(names.get(64));
  }

  @Test public void publicOpponentRequiresKnownRole() {
    ReplayClip clip = new ReplayClip();
    clip.names.remember(0, "Local only");
    clip.fromRelay = true;
    assertNull(ReplayTargets.member(clip, 0));
    clip.broadcastOpponent = "Red";
    assertNull(ReplayTargets.member(clip, 0));
    clip.publicTrack = true;
    assertEquals("Red", ReplayTargets.member(clip, 0));
    clip.pkVictim = "Green";
    assertEquals("Green", ReplayTargets.member(clip, 0));
    assertNull(ReplayTargets.member(clip, 1));
  }

  @Test public void stackedNamesScaleAndExpireWithFrame() {
    ReplayRaster raster = new ReplayRaster();
    ReplayTargets picks = raster.targets;
    raster.reset(10,10,0,0,0,1000);
    picks.actor(2042, "Zulrah", 10.1f, 10.5f);
    picks.actor(-1, "Demo", 10.2f, 10.8f);
    raster.dot(new float[] {354,204,1}, 7, 0xff00ff);
    picks.actor(100, null, 11.5f, 10.5f);
    raster.dot(new float[] {400,204,1}, 7, 0xabcdef);
    var stacked=picks.menu(177,102,354,204,"Demo",126,null);
    assertEquals(2,stacked.rows.size());
    assertEquals(" Demo",stacked.rows.get(0).target);
    assertEquals(java.awt.Color.WHITE,stacked.rows.get(0).targetColor);
    assertEquals(" Zulrah",stacked.rows.get(1).target);
    assertEquals(java.awt.Color.YELLOW,stacked.rows.get(1).targetColor);
    var unnamed=picks.menu(400,204,708,408,"Demo",126,null);
    assertEquals(1,unnamed.rows.size());
    assertEquals(" NPC #100",unnamed.rows.get(0).target);
    assertEquals(java.awt.Color.YELLOW,unnamed.rows.get(0).targetColor);
    assertNull(picks.menu(2,2,708,408,"Demo",126,null));
    assertNull(picks.menu(708,204,708,408,"Demo",126,null));
    raster.reset(10,10,0,0,0,1000);
    assertNull(picks.menu(177,102,354,204,"Demo",126,null));
  }
}
