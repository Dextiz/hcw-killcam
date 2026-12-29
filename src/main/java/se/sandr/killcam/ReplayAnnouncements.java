package se.sandr.killcam;

import java.util.LinkedHashMap;
import lombok.AllArgsConstructor;
import static se.sandr.killcam.RecentDeaths.playerKey;

final class ReplayAnnouncements<T> {
  private final Buffer<Announcement> announcements = new Buffer<>();
  private final Buffer<Waiting<T>> waiting = new Buffer<>();

  Match<T> receive(String player, String claimedKiller, long now, T replay) {
    expire(now);
    String victim = playerKey(player);
    var announcement = announcements.get(victim);
    if (announcement == null) {
      String key = claimedKiller == null ? victim : pair(victim, claimedKiller);
      if (!waiting.containsKey(key)) waiting.put(key, new Waiting<>(now + 15_000, replay));
      return null;
    }
    if (claimedKiller == null) {
      if (announcement.deathUsed) return null;
      announcement.deathUsed = true;
    } else {
      if (announcement.pkUsed || !announcement.death.killedBy(claimedKiller)) return null;
      announcement.pkUsed = true;
    }
    return new Match<>(announcement.death, replay, null);
  }

  Match<T> announce(DeathBroadcast.Death death, int messageTime, long now) {
    expire(now);
    String key = playerKey(death.player);
    var previous = announcements.get(key);
    if (previous != null && messageTime <= previous.messageTime) return null;
    if (previous != null) announcements.remove(key);
    var victim = waiting.remove(key);
    var killer = death.killer == null ? null : waiting.remove(pair(key, death.killer));
    announcements.put(key, new Announcement(death, messageTime, now + 90_000, victim != null, killer != null));
    if (killer != null) return new Match<>(death, killer.replay, victim == null ? null : victim.replay);
    return victim == null ? null : new Match<>(death, victim.replay, null);
  }

  private static String pair(String victim, String killer) { return victim + '|' + playerKey(killer); }

  void expire(long now) {
    announcements.values().removeIf(item -> item.expiresAt <= now);
    waiting.values().removeIf(item -> item.expiresAt <= now);
  }

  void clear() {
    announcements.clear();
    waiting.clear();
  }

  private static final class Buffer<V> extends LinkedHashMap<String, V> {
    @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, V> eldest) {
      return size() > 128;
    }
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
