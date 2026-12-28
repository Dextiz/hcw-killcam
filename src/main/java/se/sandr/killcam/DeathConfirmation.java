package se.sandr.killcam;

final class DeathConfirmation {
  enum Signal { DEATH, CHOICE, ANNOUNCEMENT }

  private static final long EARLY_MS = 5000;
  static final long ANNOUNCEMENT_MS = 15000;
  private String player;
  private int world;
  private long death = -1, choice = -1, announcement = -1, marker = -1;
  private DeathLife life = DeathLife.AWAIT_ZERO;
  private final DeathAck ack = new DeathAck();

  void reset() {
    player = null;
    death = choice = announcement = marker = -1;
    life = DeathLife.AWAIT_ZERO;
    ack.reset();
  }

  boolean active(long now) {
    if (player == null) return false;
    long expiry = marker >= 0 ? marker + ReplayRecorder.CONFIRM_WINDOW
        : Math.max(death, Math.max(choice, announcement)) + EARLY_MS;
    if (now > expiry) reset();
    return player != null && life != DeathLife.CONFIRMED;
  }

  boolean matches(String name, int world) {
    return player != null && this.world == world && name != null && player.equals(RecentDeaths.playerKey(name));
  }

  boolean pending(int world, long now) {
    return this.world == world && marker >= 0 && life != DeathLife.CONFIRMED && now - marker <= ReplayRecorder.CONFIRM_WINDOW;
  }

  boolean duringLoad(int world, Signal signal, String announcedPlayer, long now) {
    if (!active(now) || this.world != world) return false;
    if (signal == Signal.CHOICE) choice = now;
    else if (signal == Signal.ANNOUNCEMENT && matches(announcedPlayer, world)) announcement = now;
    else return false;
    return true;
  }

  void health(String name, int world, int hp) {
    if (marker < 0 || !matches(name, world)) return;
    life = life.health(hp);
  }

  void signal(String name, int world, Signal signal, long now) {
    signal(name, world, signal, now, true);
  }

  void signal(String name, int world, Signal signal, long now, boolean canStartNextLife) {
    boolean nextDeath = signal == Signal.DEATH && canStartNextLife && life == DeathLife.RECOVERED
        && now - marker > ReplayClip.AFTER && (ack.failed() || evidence(now) < 0);
    if (!matches(name, world) || nextDeath || marker >= 0 && now - marker > ReplayRecorder.CONFIRM_WINDOW) {
      reset();
      player = RecentDeaths.playerKey(name);
      this.world = world;
    }
    if (life == DeathLife.CONFIRMED) return;
    switch (signal) {
      case DEATH: death = now; break;
      case CHOICE: choice = now; break;
      case ANNOUNCEMENT: announcement = now; break;
    }
  }

  boolean needsMarker(long now) {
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
    life = observedZero ? DeathLife.ZERO : DeathLife.AWAIT_ZERO;
  }

  void markerQueued(long time) { if (marker == time) ack.markerQueued(); }
  void markerResult(long time, boolean ok) { if (marker == time) ack.markerResult(ok); }
  void confirmQueued(long time) { if (marker == time) ack.confirmQueued(); }
  void confirmResult(long time, boolean ok) {
    if (marker == time && ack.confirmResult(ok)) confirmed();
  }

  long ready(long now) { return ack.ready() ? evidence(now) : -1; }

  private long evidence(long now) {
    if (life == DeathLife.CONFIRMED || marker < 0 || now < marker || now - marker > ReplayRecorder.CONFIRM_WINDOW) return -1;
    boolean dialog = choice >= 0 && choice >= marker - EARLY_MS;
    boolean announced = announcement >= 0 && announcement >= marker - EARLY_MS
        && announcement <= marker + ANNOUNCEMENT_MS;
    return dialog || announced ? marker : -1;
  }

  void confirmed() { life = DeathLife.CONFIRMED; ack.reset(); }
}
