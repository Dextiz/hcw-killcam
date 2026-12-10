package se.sandr.killcam;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Keeps compact local replays available to the chat menu. */
final class RecentDeaths {
  static final long RETENTION_MS = TimeUnit.HOURS.toMillis(1);
  private static final long MAX_CLIP_DELAY_MS = TimeUnit.SECONDS.toMillis(90);
  private static final long MAX_BROADCAST_DELAY_MS = TimeUnit.SECONDS.toMillis(15);
  private static final int CAPACITY = 512;
  private final Deque<Death> deaths = new ArrayDeque<>();
  private long sequence;
  private boolean closed;

  static final class Death {
    final long id;
    final String player;
    final int revision;
    final long receivedAt;
    final long expiresAt;
    final boolean pk;
    final ReplayStats stats;
    final byte[] data;

    Death(long id, ReplayClip clip, byte[] data, long receivedAt, long expiresAt) {
      this.id = id;
      player = playerKey(clip.deceased());
      revision = clip.revision;
      this.receivedAt = receivedAt;
      this.expiresAt = expiresAt;
      pk = clip.pkVictim != null;
      stats = clip.stats;
      this.data = data;
    }

    boolean matches(String player, long announcedAt) {
      long delay = receivedAt - announcedAt;
      return this.player.equals(playerKey(player))
          && delay >= -MAX_BROADCAST_DELAY_MS && delay <= MAX_CLIP_DELAY_MS;
    }
  }

  static String playerKey(String name) {
    return name.replace('\u00a0', ' ').replace('_', ' ').strip().toLowerCase(Locale.ROOT);
  }

  synchronized void remember(ReplayClip clip, byte[] data, long receivedAt, long expiresAt) {
    if (closed || clip.test || clip.normalWorld) return;
    if (deaths.size() >= CAPACITY) deaths.removeFirst();
    deaths.addLast(new Death(++sequence, clip, data, receivedAt, expiresAt));
  }

  synchronized Death find(String name, long announcedAt, int revision, long now) {
    expire(now);
    Death match = null;
    Death pk = null;
    boolean multiplePk = false;
    for (Death death : deaths) {
      if (death.revision != revision || !death.matches(name, announcedAt)) continue;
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
      if (death.revision == revision && (player == null || death.player.equals(player))) return death;
    }
    return null;
  }

  synchronized boolean available() {
    return !deaths.isEmpty();
  }

  synchronized Death get(long id, long now) {
    expire(now);
    for (Death death : deaths) if (death.id == id) return death;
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
