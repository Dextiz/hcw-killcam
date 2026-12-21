package se.sandr.killcam;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.Set;

/** Compact unread state. Never retains the replay payload or references to a game actor. */
final class ReplayInbox {
  private static final class Notice {
    final UUID id;
    final int kind, total, fingerprint;
    final String player;
    final long expiresAt, at;
    final boolean pk;
    Notice(RecentDeaths.Death entry) {
      id = entry.id;
      kind = entry.kind;
      total = entry.filterTotal;
      fingerprint = Arrays.hashCode(entry.data);
      player = entry.player;
      at = entry.receivedAt;
      expiresAt = entry.expiresAt;
      pk = entry.pk;
    }
  }
  private final List<Notice> queue = new ArrayList<>();
  private final List<Notice> seen = new ArrayList<>();
  private volatile int count;
  private volatile int mask = ReplayDetails.HCW, minimum;

  private volatile Set<String> players; // null means all. No friends or clan names leave the client.
  private boolean collectIcons = true;

  synchronized void icons(boolean enabled) {
    collectIcons = enabled;
    if (!enabled) {
      queue.clear();
      count = 0;
    }
  }

  synchronized boolean audience(Set<String> names) {
    if (java.util.Objects.equals(players, names)) return false;
    players = names == null ? null : Set.copyOf(names);
    queue.removeIf(n -> !allowed(n.kind, n.total, n.player));
    count = queue.size();
    return true;
  }

  boolean allowed(int kind, int total, String name) {
    Set<String> permitted = players;
    return allowed(kind, total) && (permitted == null || permitted.contains(RecentDeaths.playerKey(name)));
  }

  int count() { return count; }
  boolean allowed(int kind,int total) { return (mask & kind) != 0 && total >= minimum; }

  synchronized void configure(int types, int level) {
    mask = types;
    minimum = level;
    queue.removeIf(n -> !allowed(n.kind,n.total));
    count = queue.size();
  }

  synchronized boolean offer(RecentDeaths.Death entry) {
    if (!allowed(entry.kind,entry.filterTotal,entry.player)) return false;
    Notice next = new Notice(entry);
    for (Notice old:seen) {
      if (old.id.equals(next.id) || old.kind == next.kind && old.player.equals(next.player)
          && Math.abs(old.at-next.at) <= 90000 && (old.fingerprint == next.fingerprint
              || old.pk != next.pk && old.kind == ReplayDetails.HCW)) return false;
    }
    if (seen.size() >= 512) queue.remove(seen.remove(0));
    if (collectIcons) queue.add(next);
    seen.add(next);
    count = queue.size();
    return true;
  }

  synchronized void expire(long now) {
    queue.removeIf(n -> n.expiresAt <= now);
    seen.removeIf(n -> n.expiresAt <= now);
    count = queue.size();
  }

  synchronized UUID first() { return queue.isEmpty() ? null : queue.get(0).id; }
  synchronized void dismiss(UUID id) {
    if (id != null) queue.removeIf(n -> n.id.equals(id));
    count = queue.size();
  }
  synchronized void played(UUID id, ReplayClip clip) {
    queue.removeIf(n -> n.id.equals(id) || clip.playedFingerprint != null
        && n.fingerprint == clip.playedFingerprint && n.kind == clip.kind
        && n.player.equals(RecentDeaths.playerKey(clip.deceased())));
    count = queue.size();
  }
  synchronized void clear() { queue.clear(); seen.clear(); count=0; }
}
