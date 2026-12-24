package se.sandr.killcam;

/** Correlate one character's HCW loss signals in either order (client thread). */
final class DeathConfirmation {
  enum Signal { DEATH, CHOICE, ANNOUNCEMENT }

  private static final long EARLY_MS = 5000;
  private static final long ANNOUNCEMENT_MS = 15000;
  private String player;
  private int world;
  private long death = -1, choice = -1, announcement = -1, marker = -1;
  private boolean confirmed, sawZero, recovered;

  void reset() {
    player = null;
    death = choice = announcement = marker = -1;
    confirmed = sawZero = recovered = false;
  }

  boolean active(long now) {
    if (player == null) return false;
    long expiry = marker >= 0 ? marker + ReplayRecorder.CONFIRM_WINDOW
        : Math.max(death, Math.max(choice, announcement)) + EARLY_MS;
    if (now > expiry) reset();
    return player != null && !confirmed;
  }

  boolean matches(String name, int world) {
    return player != null && this.world == world && name != null && player.equals(RecentDeaths.playerKey(name));
  }

  boolean pending(int world, long now) {
    return this.world == world && marker >= 0 && !confirmed && now - marker <= ReplayRecorder.CONFIRM_WINDOW;
  }

  // Scene transitions may unload players between fatal hit and notice.
  // Never capture based on announcement names.
  boolean duringLoad(int world, Signal signal, String announcedPlayer, long now) {
    if (!active(now) || this.world != world) return false;
    if (signal == Signal.CHOICE) choice = now;
    else if (signal == Signal.ANNOUNCEMENT && matches(announcedPlayer, world)) announcement = now;
    else return false;
    return true;
  }

  // Use observed HP, not synthetic replay death-frame zero.
  void health(String name, int world, int hp) {
    if (marker < 0 || confirmed || recovered || !matches(name, world)) return;
    if (hp == 0) sawZero = true;
    else if (hp > 0 && sawZero) recovered = true;
  }

  void signal(String name, int world, Signal signal, long now) {
    signal(name, world, signal, now, true);
  }

  void signal(String name, int world, Signal signal, long now, boolean canStartNextLife) {
    // ActorDeath/chat may straddle post-roll; retain corroborated markers pending worker confirmation.
    boolean nextDeath = signal == Signal.DEATH && canStartNextLife && recovered
        && !confirmed && now - marker > ReplayClip.AFTER && ready(now) < 0;
    if (!matches(name, world) || nextDeath || marker >= 0 && now - marker > ReplayRecorder.CONFIRM_WINDOW) {
      reset();
      player = RecentDeaths.playerKey(name);
      this.world = world;
    }
    if (confirmed) return;
    switch (signal) {
      case DEATH: death = now; break;
      case CHOICE: choice = now; break;
      case ANNOUNCEMENT: announcement = now; break;
    }
  }

  boolean needsMarker(long now) {
    // Choice + exact self announcement covers missing ActorDeath.
    return marker < 0 && (recent(death, now) || recent(choice, now) && recent(announcement, now));
  }

  private static boolean recent(long time, long now) {
    return time >= 0 && now >= time && now - time <= EARLY_MS;
  }

  void marked(long time) {
    marked(time, false);
  }

  void marked(long time, boolean observedZero) {
    if (marker >= 0) return;
    marker = time;
    sawZero = observedZero;
  }

  long ready(long now) {
    if (confirmed || marker < 0 || now < marker || now - marker > ReplayRecorder.CONFIRM_WINDOW) return -1;
    boolean dialog = choice >= 0 && choice >= marker - EARLY_MS;
    boolean announced = announcement >= 0 && announcement >= marker - EARLY_MS
        && announcement <= marker + ANNOUNCEMENT_MS;
    return dialog || announced ? marker : -1;
  }

  void confirmed() { confirmed = true; }
}
