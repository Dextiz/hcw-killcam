package se.sandr.killcam;

import se.sandr.killcam.KillCamRuntime.Sample;

final class LocalLife {
  private static final long CHAT_GRACE_MS = 15000;
  private String name;
  private int world, revision;
  private long marked, aliveSince;
  private boolean sawZero;

  void clear() {
    name = null;
  }

  void start(Sample s, long now) {
    name = s.name;
    world = s.world;
    revision = s.revision;
    marked = now;
    aliveSince = -1;
    sawZero = s.state.hp == 0;
  }

  private boolean same(Sample s, long now) {
    if (name == null) return false;
    if (now < marked
        || now - marked > ReplayRecorder.CONFIRM_WINDOW
        || world != s.world
        || revision != s.revision
        || !name.equals(s.name)) {
      clear();
      return false;
    }
    return true;
  }

  boolean duplicateDuringLoad(Sample s, long now, boolean newLoad) {
    return same(s, now)
        && (aliveSince < 0
            || now - aliveSince < ReplayRecorder.LOAD_GRACE_MS
            || !newLoad && now - marked < CHAT_GRACE_MS);
  }

  boolean observe(Sample s, long now) {
    if (!s.ordinaryDev() || !same(s, now)) return false;
    if (s.state.hp == 0) {
      if (aliveSince >= 0 && (sawZero || now - aliveSince >= ReplayRecorder.LOAD_GRACE_MS)) {
        clear();
        return false;
      }
      sawZero = true;
      aliveSince = -1;
    } else if (s.state.hp > 0 && aliveSince < 0) aliveSince = now;
    if (!s.death) return false;
    if (aliveSince < 0 || now - aliveSince < ReplayRecorder.LOAD_GRACE_MS) return true;
    return s.devChatDeath && now - marked < CHAT_GRACE_MS;
  }
}
