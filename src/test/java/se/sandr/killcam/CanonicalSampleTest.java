package se.sandr.killcam;

import static org.junit.Assert.*;
import java.util.Deque;
import org.junit.Test;

public class CanonicalSampleTest {
  @SuppressWarnings("unchecked")
  private static Deque<KillCamRuntime.Sample> history(ReplayRecorder recorder) throws Exception {
    var field = ReplayRecorder.class.getDeclaredField("history");
    field.setAccessible(true);
    return (Deque<KillCamRuntime.Sample>) field.get(recorder);
  }

  @Test public void shareTimedSampleAcrossRecordingsButKeepDeathProjectionIsolated() throws Exception {
    var a = new ReplayRecorder(); var b = new ReplayRecorder();
    var frame = ReplayFixture.sample(100,243).at(100);
    assertFalse(a.sample(frame)); assertFalse(b.sample(frame));
    assertSame(frame,history(a).peekLast()); assertSame(frame,history(b).peekLast());
    var raw = ReplayFixture.sample(ReplayFixture.DEATH,243).at(ReplayFixture.DEATH);
    raw.state.hp = 42;
    assertTrue(a.sample(raw)); assertTrue(b.sample(raw));
    assertEquals(42,raw.state.hp);
    assertEquals(0,history(a).peekLast().state.hp);
    assertEquals(0,history(b).peekLast().state.hp);
    assertNotSame(raw,history(a).peekLast());
    assertNotSame(history(a).peekLast().state,history(b).peekLast().state);
  }
}
