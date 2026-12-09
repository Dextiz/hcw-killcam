package se.sandr.killcam;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Correlates incoming replays with the viewer's own game broadcasts on the replay worker. */
final class ReplayAnnouncements<T> {
  private static final long REPLAY_WAIT = TimeUnit.SECONDS.toMillis(15);
  private static final long ANNOUNCEMENT_WAIT = TimeUnit.SECONDS.toMillis(90);
  private static final int CAPACITY = 128;
  private final Map<String, Announcement> announcements = new LinkedHashMap<>();
  private final Map<String, Waiting<T>> waiting = new LinkedHashMap<>();

  T receive(String player, long now, T replay) {
    expire(now);
    String key = RecentDeaths.playerKey(player);
    Announcement announcement = announcements.get(key);
    if (announcement != null) {
      if (announcement.used) return null;
      announcement.used = true;
      return replay;
    }
    if (!waiting.containsKey(key)) put(waiting, key, new Waiting<>(now + REPLAY_WAIT, replay));
    return null;
  }

  T announce(String player, int messageTime, long now) {
    expire(now);
    String key = RecentDeaths.playerKey(player);
    Announcement previous = announcements.get(key);
    if (previous != null && messageTime <= previous.messageTime) return null;
    Waiting<T> match = waiting.remove(key);
    put(announcements, key, new Announcement(messageTime, now + ANNOUNCEMENT_WAIT, match != null));
    return match == null ? null : match.replay;
  }

  void expire(long now) {
    announcements.values().removeIf(announcement -> announcement.expiresAt <= now);
    waiting.values().removeIf(replay -> replay.expiresAt <= now);
  }

  void clear() {
    announcements.clear();
    waiting.clear();
  }

  private static <T> void put(Map<String, T> map, String player, T value) {
    map.remove(player);
    if (map.size() >= CAPACITY) map.remove(map.keySet().iterator().next());
    map.put(player, value);
  }

  private static final class Announcement {
    final int messageTime;
    final long expiresAt;
    boolean used;

    Announcement(int messageTime, long expiresAt, boolean used) {
      this.messageTime = messageTime;
      this.expiresAt = expiresAt;
      this.used = used;
    }
  }

  private static final class Waiting<T> {
    final long expiresAt;
    final T replay;

    Waiting(long expiresAt, T replay) {
      this.expiresAt = expiresAt;
      this.replay = replay;
    }
  }
}
