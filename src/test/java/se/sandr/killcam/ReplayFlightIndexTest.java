package se.sandr.killcam;

import org.junit.Test;
import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayFlightIndex.*;

public class ReplayFlightIndexTest {
  @Test public void targetIdentifiersCannotAliasPlayerOrTile() {
    assertNotEquals(LOCAL, memberRef(0));
    assertNotEquals(NONE, memberRef(0));
    assertEquals(0, memberKey(memberRef(0)));
    assertEquals(-1, memberKey(LOCAL));
    assertEquals(-1, memberKey(NONE));
    var clip = ReplayFixture.clip(243);
    var shot = new ReplayCrowd.Shot(1000, 88, 0, 550, 3223, 3218, 3224, 3218).tracking(0);
    assertEquals(memberRef(0), Event.crowd(clip, shot).to);
    assertEquals(LOCAL, Event.crowd(clip, shot.tracking(ReplayCrowd.Shot.LOCAL)).to);
    assertEquals(NONE, Event.crowd(clip, shot.tracking(ReplayCrowd.Shot.TILE)).to);
  }

  @Test public void repeatedAlignmentUsesOnlyRecordedUnambiguousHits() {
    var clip = ReplayFixture.clip(243);
    for (var frame : clip.frames) {
      frame.state.shot = null;
      frame.state.hit = null;
    }
    clip.crowd.shots.clear();
    var shot = new ReplayCrowd.Shot(1000, 88, 0, 550, 3223, 3218, 3224, 3218).tracking(0);
    clip.crowd.shots.add(shot);
    var hit = clip.frames.get(clip.frameAt(1600));
    assertEquals(1600, hit.time);
    hit.state.hitPlayer = 0;
    hit.state.hit = new int[]{0,5};
    var index = new ReplayFlightIndex(clip);
    var event = index.events.get(0);
    ReplayImpacts.align(clip, index.events);
    assertEquals(600, event.playDuration());
    ReplayImpacts.align(clip, index.events);
    assertEquals(600, event.playDuration());
    var ambiguous = clip.frames.get(clip.frameAt(1500));
    ambiguous.state.hitPlayer = 0;
    ambiguous.state.hit = new int[]{0,7};
    ReplayImpacts.align(clip, index.events);
    assertEquals(550, event.playDuration());
    assertEquals(550, shot.duration);
  }
}
