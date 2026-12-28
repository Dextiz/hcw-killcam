package se.sandr.killcam;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import lombok.AllArgsConstructor;

final class ReplayAnnouncements<T> {
  private static final long REPLAY_WAIT = TimeUnit.SECONDS.toMillis(15);
  private static final long ANNOUNCEMENT_WAIT = TimeUnit.SECONDS.toMillis(90);
  private static final int CAPACITY = 128;
  private final Map<String, Announcement> announcements = new LinkedHashMap<>();
  private final Map<String, Waiting<T>> waiting = new LinkedHashMap<>();

  Match<T> receive(String player, String claimedKiller, long now, T replay) {
    expire(now);
    String key = RecentDeaths.playerKey(player);
    Announcement announcement = announcements.get(key);
    if (announcement != null) {
      if (claimedKiller != null) {
        if (announcement.pkUsed || !announcement.death.killedBy(claimedKiller)) return null;
        announcement.pkUsed = true;
      } else {
        if (announcement.deathUsed) return null;
        announcement.deathUsed = true;
      }
      return new Match<>(announcement.death, replay, null);
    }
    String candidate = waitingKey(key, claimedKiller);
    if (!waiting.containsKey(candidate)) put(waiting, candidate, new Waiting<>(now + REPLAY_WAIT, replay));
    return null;
  }

  Match<T> announce(DeathBroadcast.Death death, int messageTime, long now) {
    expire(now);
    String key = RecentDeaths.playerKey(death.player);
    Announcement previous = announcements.get(key);
    if (previous != null && messageTime <= previous.messageTime) return null;
    Waiting<T> deathClip = waiting.remove(key);
    Waiting<T> pkClip = death.killer == null ? null : waiting.remove(waitingKey(key, death.killer));
    Waiting<T> match = pkClip == null ? deathClip : pkClip;
    put(announcements, key, new Announcement(death, messageTime, now + ANNOUNCEMENT_WAIT,
        deathClip != null, pkClip != null));
    return match == null ? null : new Match<>(death, match.replay,
        pkClip != null && deathClip != null ? deathClip.replay : null);
  }

  private static String waitingKey(String victim, String killer) {
    return killer == null ? victim : victim + '|' + RecentDeaths.playerKey(killer);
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

  @AllArgsConstructor
  private static final class Announcement {
    final DeathBroadcast.Death death;
    final int messageTime;
    final long expiresAt;
    boolean deathUsed, pkUsed;

  }

  @AllArgsConstructor
  static final class Match<T> {
    final DeathBroadcast.Death death;
    final T replay, also;

  }

  @AllArgsConstructor
  private static final class Waiting<T> {
    final long expiresAt;
    final T replay;

  }
}
