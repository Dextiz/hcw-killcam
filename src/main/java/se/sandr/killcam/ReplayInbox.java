package se.sandr.killcam;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

final class ReplayInbox {
  private static final class Notice extends ReplayFiles.Identity {
    final int kind, total, fingerprint;
    final String player;
    final long expiresAt;
    boolean unread;

    Notice(RecentDeaths.Death entry, boolean unread) {
      super(entry.id, entry.receivedAt, entry.pk);
      kind = entry.kind;
      total = entry.filterTotal;
      fingerprint = Arrays.hashCode(entry.data);
      player = entry.player;
      expiresAt = entry.expiresAt;
      this.unread = unread;
    }

    boolean same(Notice next) {
      return id.equals(next.id) || kind == next.kind && player.equals(next.player)
          && Math.abs(receivedAt-next.receivedAt) <= 90000 && (fingerprint == next.fingerprint
              || pk != next.pk && kind == ReplayDetails.HCW);
    }
  }

  private final List<Notice> seen = new ArrayList<>();
  private volatile int count;
  private volatile int mask = ReplayDetails.HCW, minimum;
  private volatile Set<String> players;
  private boolean collectIcons = true;

  synchronized void icons(boolean enabled) {
    collectIcons = enabled;
    if (!enabled) markRead(n -> true);
  }

  synchronized boolean audience(Set<String> names) {
    if (Objects.equals(players, names)) return false;
    players = names == null ? null : Set.copyOf(names);
    markRead(n -> !allowed(n.kind, n.total, n.player));
    return true;
  }

  boolean allowed(int kind, int total, String name) {
    Set<String> permitted = players;
    return allowed(kind, total) && (permitted == null || permitted.contains(RecentDeaths.playerKey(name)));
  }

  int count() { return count; }
  boolean allowed(int kind, int total) { return (mask & kind) != 0 && total >= minimum; }

  synchronized void configure(int types, int level) {
    mask = types;
    minimum = level;
    markRead(n -> !allowed(n.kind, n.total));
  }

  synchronized boolean offer(RecentDeaths.Death entry) {
    if (!allowed(entry.kind, entry.filterTotal, entry.player)) return false;
    Notice next = new Notice(entry, collectIcons);
    for (Notice old : seen) if (old.same(next)) return false;
    boolean evicted = seen.size() >= 512 && seen.remove(0).unread;
    seen.add(next);
    count += (next.unread ? 1 : 0) - (evicted ? 1 : 0);
    return true;
  }

  synchronized void expire(long now) {
    markRead(n -> n.expiresAt <= now);
    seen.removeIf(n -> n.expiresAt <= now);
  }

  synchronized UUID first() {
    for (Notice n : seen) if (n.unread) return n.id;
    return null;
  }

  synchronized void dismiss(UUID id) { markRead(n -> n.id.equals(id)); }

  synchronized void played(UUID id, ReplayClip clip) {
    markRead(n -> n.id.equals(id) || clip.playedFingerprint != null
        && n.fingerprint == clip.playedFingerprint && n.kind == clip.kind
        && n.player.equals(RecentDeaths.playerKey(clip.deceased())));
  }

  private void markRead(Predicate<Notice> matches) {
    int remaining = count;
    for (Notice notice : seen) if (notice.unread && matches.test(notice)) {
      notice.unread = false;
      remaining--;
    }
    count = remaining;
  }

  synchronized void clear() { seen.clear(); count = 0; }
}
