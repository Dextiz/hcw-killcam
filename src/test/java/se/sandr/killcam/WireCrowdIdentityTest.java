package se.sandr.killcam;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import org.junit.Test;

public class WireCrowdIdentityTest {
  @Test public void privateSparseKeysAndReorderingRetainEveryPose() throws Exception {
    ReplayClip clip = ReplayPrecisionTest.measured(3);
    for (int i=0; i<clip.crowd.frames.size(); i++) {
      var members = clip.crowd.frames.get(i).members;
      members[0] = new ReplayCrowd.Member(65535, members[0].model, members[0].actor);
      if ((i & 1) != 0) Collections.reverse(Arrays.asList(members));
    }
    byte[] data = ReplayCodec.encodePrivate(clip);
    ReplayClip restored = ReplayCodec.decode(data);
    compareRows(clip, restored, true);
    assertArrayEquals(data, ReplayCodec.encodePrivate(restored));
    var members=clip.crowd.frames.get(0).members;
    members[1]=members[0];
    assertThrows(IOException.class, () -> ReplayCodec.encodePrivate(clip));
  }

  @Test public void legacyRemappingUsesFirstAppearanceAcrossReordering() throws Exception {
    ReplayClip clip = ReplayFixture.multiPvpClip(243);
    for(int i=1;i<clip.crowd.frames.size();i+=2) Collections.reverse(Arrays.asList(clip.crowd.frames.get(i).members));
    byte[] data=ReplayCodec.encode(clip);
    compareRows(clip,ReplayCodec.decode(data),false);
  }

  private static void compareRows(ReplayClip expected,ReplayClip actual,boolean rich) {
    assertEquals(expected.crowd.frames.size(),actual.crowd.frames.size());
    var keys=new HashMap<Integer,Integer>();
    for(int i=0;i<expected.crowd.frames.size();i++) {
      var a=expected.crowd.frames.get(i);var b=actual.crowd.frames.get(i);
      assertEquals(a.time,b.time);assertEquals(a.members.length,b.members.length);
      for(int j=0;j<a.members.length;j++) {
        var x=a.members[j];var y=b.members[j];
        int key=rich?x.key:keys.computeIfAbsent(x.key,k->keys.size());
        assertEquals(key,y.key);assertEquals(x.model,y.model);
        assertArrayEquals(new int[]{x.actor.x,x.actor.y,x.actor.yaw,x.actor.seq,x.actor.frame},
            new int[]{y.actor.x,y.actor.y,y.actor.yaw,y.actor.seq,y.actor.frame});
      }
    }
  }
}