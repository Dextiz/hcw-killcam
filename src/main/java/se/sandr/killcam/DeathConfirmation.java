package se.sandr.killcam;

final class DeathConfirmation extends DeathLife {
  enum Signal { DEATH, CHOICE, ANNOUNCEMENT }

  private static final long EARLY_MS = 5000;
  static final long ANNOUNCEMENT_MS = 15000;
  private long death = -1, choice = -1, announcement = -1;

  @Override void reset() {
    owner = null;
    death = choice = announcement = -1;
    clearMarker();
  }

  boolean active(long now) {
    if (owner == null) return false;
    if (marker >= 0 ? expired(now) : now > Math.max(death, Math.max(choice, announcement)) + EARLY_MS) reset();
    return owner != null && ack != Ack.CONFIRMED;
  }

  @Override boolean matches(String name, int world) {
    return name != null && super.matches(RecentDeaths.playerKey(name), world);
  }

  boolean pending(int world, long now) {
    return this.world == world && marker >= 0 && ack != Ack.CONFIRMED && !expired(now);
  }

  boolean localDeathAllowed(String name, int world, int hp, long now) {
    return !matches(name, world) || hp == 0 && newLife(now);
  }

  boolean duringLoad(int world, Signal signal, String announcedPlayer, long now) {
    if (!active(now) || this.world != world) return false;
    if (signal == Signal.CHOICE) choice = now;
    else if (signal == Signal.ANNOUNCEMENT && matches(announcedPlayer, world)) announcement = now;
    else return false;
    return true;
  }

  void signal(String name, int world, Signal signal, long now, boolean canStartNextLife) {
    boolean nextDeath = signal == Signal.DEATH && canStartNextLife && newLife(now);
    if (!matches(name, world) || nextDeath || expired(now)) begin(RecentDeaths.playerKey(name), world);
    if (ack == Ack.CONFIRMED) return;
    if (signal == Signal.DEATH) death = now;
    else if (signal == Signal.CHOICE) choice = now;
    else if (signal == Signal.ANNOUNCEMENT) announcement = now;
  }

  boolean needsMarker(long now) {
    return marker < 0 && (recent(death, now) || recent(choice, now) && recent(announcement, now));
  }

  private static boolean recent(long time, long now) {
    return time >= 0 && now >= time && now - time <= EARLY_MS;
  }

  @Override boolean evidence(long now) {
    long earliest = Math.max(0, marker - EARLY_MS);
    return now >= marker && (choice >= earliest || announcement >= earliest && announcement <= marker + ANNOUNCEMENT_MS);
  }
}
