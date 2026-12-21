package se.sandr.killcam;

import java.util.*;
import java.util.concurrent.TimeUnit;

/** Keeps compact local replays available to the chat menu. */
final class RecentDeaths {
  static final long RETENTION_MS = TimeUnit.HOURS.toMillis(1);
  private static final long MAX_CLIP_DELAY_MS = TimeUnit.SECONDS.toMillis(90);
  private static final long MAX_BROADCAST_DELAY_MS = TimeUnit.SECONDS.toMillis(15);
  private static final int CAPACITY = 512;
  private final Deque<Death> deaths = new ArrayDeque<>();
  private boolean closed;

  enum Delivery {
    LOCAL("Local"), SENDING("Sending…"), SENT("Shared"), FAILED("Failed"), PRIVATE("Local only");
    final String label;
    Delivery(String label) { this.label = label; }
  }

  static final class Death {
    final UUID id;
    final String player;
    final String displayName;
    final int revision, kind;
    int filterTotal;
    final long receivedAt;
    boolean estimatedTime, cacheQueued, chatLinked;
    final long expiresAt;
    final boolean pk;
    final String pkKiller;
    final ReplayStats stats;
    final byte[] data, trackSelection;
    final boolean fromRelay;
    // Only the recorder sets ownerName. The archived level belongs to the deceased (0 if unknown).
    final String ownerName;
    final int ownTotal;
    volatile Delivery delivery;
    volatile ReplayUpload upload;
    volatile boolean visible;
    String broadcastOpponent;

    Death(UUID id, ReplayClip clip, byte[] data, long receivedAt, long expiresAt, boolean visible) {
      this(id, clip, data, receivedAt, expiresAt, visible, false);
    }

    Death(UUID id, ReplayClip clip, byte[] data, long receivedAt, long expiresAt, boolean visible, boolean ownRecording) {
      this.id = id;
      ownTotal = ownRecording && clip.isOwnRecording() ? clip.archiveTotalLevel : -1;
      ownerName = ownTotal >= 0 ? clip.name : null;
      displayName = clip.deceased();
      player = playerKey(displayName);
      revision = clip.revision;
      kind = clip.kind;
      pk = clip.pkVictim != null;
      pkKiller = pk && clip.name != null ? playerKey(clip.name) : null;
      stats = ReplayStats.forClip(clip);
      filterTotal = !pk && stats != null ? stats.total : clip.archiveTotalLevel;
      this.receivedAt = receivedAt;
      this.expiresAt = expiresAt;
      this.data = data;
      trackSelection = ownTotal >= 0 && (pk || clip.killer != null && !clip.names.empty()
          || clip.crowd.shots.stream().anyMatch(shot -> shot.npcShot))
          ? SavedTracks.encode(clip, data) : null;
      fromRelay = clip.fromRelay;
      delivery = fromRelay ? null : ownTotal >= 0 ? Delivery.PRIVATE : Delivery.LOCAL;
      this.visible = visible;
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

  // An unverified arrival can still evict a visible replay.
  synchronized boolean remember(Death death) {
    if (closed) return false;
    Death evicted = deaths.size() >= CAPACITY ? deaths.removeFirst() : null;
    deaths.addLast(death);
    return death.visible || evicted != null && evicted.visible;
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

  synchronized Death latest(String name, int revision, long now) {
    expire(now);
    String player = name == null ? null : playerKey(name);
    var newest = deaths.descendingIterator();
    while (newest.hasNext()) {
      Death death = newest.next();
      if (death.visible && death.revision == revision && (player == null || death.player.equals(player))) return death;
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
