package se.sandr.killcam;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

final class RecentDeaths {
  static final long RETENTION_MS = TimeUnit.HOURS.toMillis(1);
  static final long MAX_CLIP_DELAY_MS = TimeUnit.SECONDS.toMillis(90);
  private static final long MAX_BROADCAST_DELAY_MS = TimeUnit.SECONDS.toMillis(15);
  private static final int CAPACITY = 512;
  private static final int PUBLIC_BYTES = CAPACITY * ReplayCodec.LIMIT;
  private final Deque<Death> deaths = new ArrayDeque<>();
  private boolean closed;

  enum Delivery {
    LOCAL("Local"), SENDING("Sending…"), SENT("Shared"), FAILED("Failed"), PRIVATE("Local only");
    final String label;
    Delivery(String label) { this.label = label; }
  }

  static final class Death extends ReplayFiles.Identity {
    final String player;
    final String displayName;
    final int revision, kind;
    int filterTotal;
    boolean estimatedTime, cacheQueued, chatLinked, pairedPreview;
    final long expiresAt, recordedAt;
    final String pkKiller;
    final String opponent;
    final int marker;
    volatile Death shared;
    UUID verifiedArchiveId;
    ReplayArchiveClient.Entry archiveSelection;
    final ReplayStats stats;
    final byte[] data, trackSelection, localPlanes;
    byte[] localPov;
    private byte[] verifiedPreview, verifiedScene;
    final boolean fromRelay;
    final String ownerName;
    final int ownTotal;
    volatile Delivery delivery;
    volatile ReplayUpload upload;
    volatile boolean visible;
    volatile String broadcastOpponent;
    volatile boolean opponentChecked;

    Death(UUID id, ReplayClip clip, byte[] data, long receivedAt, long expiresAt, boolean visible) {
      this(id, clip, data, receivedAt, expiresAt, visible, false);
    }

    Death(UUID id, ReplayClip clip, byte[] data, long receivedAt, long expiresAt, boolean visible, boolean ownRecording) {
      super(id, receivedAt, clip.pkVictim != null);
      ownTotal = ownRecording && clip.isOwnRecording() ? clip.archiveTotalLevel : -1;
      ownerName = ownTotal >= 0 ? clip.name : null;
      displayName = clip.deceased();
      player = playerKey(displayName);
      revision = clip.revision;
      kind = clip.kind;
      pkKiller = pk && clip.name != null ? playerKey(clip.name) : null;
      opponent = clip.sharedNames.get(0);
      marker = clip.eventTime();
      if (!clip.fromRelay && !pk) broadcastOpponent = ReplayNames.player(clip.killer);
      stats = ReplayStats.forClip(clip);
      filterTotal = !pk && stats != null && stats.total > 0 ? stats.total : clip.archiveTotalLevel;
      this.expiresAt = expiresAt;
      recordedAt = clip.recordedAt;
      this.data = data;
      localPlanes = SavedInstances.encode(clip, data);
      trackSelection = ownTotal >= 0 && (pk || clip.killer != null && !clip.names.empty()
          || clip.crowd.shots.stream().anyMatch(shot -> shot.npcShot))
          ? SavedTracks.encode(clip, data) : null;
      fromRelay = clip.fromRelay;
      delivery = fromRelay ? null : ownTotal >= 0 ? Delivery.PRIVATE : Delivery.LOCAL;
      this.visible = visible;
    }

    void attach(RealViewPacket packet) {
      if (!fromRelay || data != packet.base) throw new IllegalArgumentException("Unrelated Real View");
      verifiedPreview = packet.companion;
      verifiedScene = packet.scene;
    }

    byte[] playbackPov() { return fromRelay ? verifiedPreview : localPov; }
    byte[] playbackScene() { return fromRelay ? verifiedScene : localPlanes; }

    private int publicBytes() {
      return !fromRelay ? 0 : data.length + (verifiedPreview == null ? 0 : verifiedPreview.length)
          + (verifiedScene == null ? 0 : verifiedScene.length);
    }

    void confirmOpponent(String name) {
      String confirmed = ReplayNames.player(name);
      if (opponentChecked && (broadcastOpponent == null || confirmed == null
          || !playerKey(broadcastOpponent).equals(playerKey(confirmed)))) confirmed = null;
      broadcastOpponent = confirmed;
      opponentChecked = true;
    }

    boolean matches(String name, long announcedAt) {
      return matchesKey(playerKey(name), announcedAt);
    }

    private boolean matchesKey(String key, long announcedAt) {
      long delay = receivedAt - announcedAt;
      return player.equals(key) && delay >= -MAX_BROADCAST_DELAY_MS && delay <= MAX_CLIP_DELAY_MS;
    }
  }

  static String playerKey(String name) {
    return name.replace('\u00a0', ' ').replace('_', ' ').strip().toLowerCase(Locale.ROOT);
  }

  synchronized Death remember(ReplayClip clip, byte[] data, long receivedAt, long expiresAt, boolean visible) {
    Death death = new Death(UUID.randomUUID(), clip, data, receivedAt, expiresAt, visible);
    remember(death);
    return death;
  }

  synchronized boolean remember(Death death) {
    if (closed) return false;
    boolean changed = death.visible;
    if (death.fromRelay) {
      int used = death.publicBytes();
      for (Death d : deaths) used += d.publicBytes();
      var oldest = deaths.iterator();
      while (used > PUBLIC_BYTES && oldest.hasNext()) {
        Death d = oldest.next();
        if (!d.fromRelay) continue;
        oldest.remove();
        used -= d.publicBytes();
        changed |= d.visible;
      }
    }
    if (deaths.size() >= CAPACITY) changed |= deaths.removeFirst().visible;
    deaths.addLast(death);
    return changed;
  }

  void remember(ReplayClip clip, byte[] data, long receivedAt, long expiresAt) {
    remember(clip, data, receivedAt, expiresAt, true);
  }

  synchronized List<Death> visibleDeaths(long now) {
    expire(now);
    List<Death> result = new ArrayList<>();
    var newest = deaths.descendingIterator();
    while (newest.hasNext()) {
      Death death = newest.next();
      if (death.visible) result.add(death);
    }
    return result;
  }

  synchronized Death find(String name, long announcedAt, int revision, long now) {
    expire(now);
    String key = playerKey(name);
    Death match = null, pk = null;
    boolean multiplePk = false;
    for (Death death : deaths) {
      if (!death.visible || death.revision != revision || !death.matchesKey(key, announcedAt)) continue;
      if (death.pk) {
        multiplePk |= pk != null;
        pk = death;
      } else {
        if (match != null) return null;
        match = death;
      }
    }
    return match != null ? match : multiplePk ? null : pk;
  }

  Death latest(String name, int revision, long now) {
    return latest(name, revision, now, entry -> true);
  }

  synchronized Death latest(String name, int revision, long now, Predicate<Death> eligible) {
    expire(now);
    String player = name == null ? null : playerKey(name);
    var newest = deaths.descendingIterator();
    while (newest.hasNext()) {
      Death death = newest.next();
      if (death.visible && death.revision == revision && (player == null || death.player.equals(player))
          && eligible.test(death)) return death;
    }
    return null;
  }

  synchronized boolean available() {
    return !deaths.isEmpty();
  }

  synchronized Death get(UUID id, long now) {
    expire(now);
    for (Death death : deaths) if (death.visible && death.id.equals(id)) return death;
    return null;
  }

  synchronized void applyNotice(Death copy, long now) {
    if (copy == null || !copy.fromRelay || copy.pk) return;
    for (Death entry : deaths) {
      if (entry == copy || !entry.opponentChecked || entry.expiresAt <= now || !entry.id.equals(copy.id)) continue;
      if (entry.fromRelay && !entry.pk && entry.player.equals(copy.player) && entry.revision == copy.revision
          && entry.marker == copy.marker && Math.abs(entry.receivedAt - copy.receivedAt) <= MAX_CLIP_DELAY_MS)
        copy.confirmOpponent(entry.broadcastOpponent);
    }
  }

  synchronized void expire(long now) {
    deaths.removeIf(death -> death.expiresAt <= now);
  }

  synchronized void clear() {
    deaths.clear();
  }

  synchronized void close() {
    closed = true;
    clear();
  }
}
