package se.sandr.killcam;

import java.util.*;
import java.util.function.Predicate;

final class RecentDeaths {
  static final long RETENTION_MS = 3_600_000, MAX_CLIP_DELAY_MS = 90_000;
  enum Delivery { LOCAL, PRIVATE, SENDING, SENT, FAILED, UNCONFIRMED }

  static String playerKey(String name) {
    return name.replace('\u00a0', ' ').replace('_', ' ').strip().toLowerCase(Locale.ROOT);
  }

  static final class Death extends ReplayFiles.Identity {
    final byte[] data, localPlanes;
    final int kind, revision, marker, ownTotal;
    final long expiresAt, recordedAt;
    final ReplayStats stats;
    final boolean fromRelay;
    final String ownerName, pkKiller, opponent;
    private RealViewPacket packet;
    byte[] localPov;
    boolean cacheQueued, chatLinked, pairedPreview;
    volatile int filterTotal;
    volatile boolean visible, opponentChecked;
    volatile String broadcastOpponent;
    volatile Death shared;
    volatile ReplayUpload upload;
    volatile Delivery delivery;
    ReplayArchiveClient.Entry archiveSelection;

    Death(UUID id, ReplayClip clip, byte[] base, long at, long expires, boolean visible) {
      this(id, clip, base, at, expires, visible, false);
    }

    Death(UUID id, ReplayClip clip, byte[] base, long at, long expires, boolean visible, boolean save) {
      super(id, at, clip.pkVictim != null, clip.deceased());
      data = base;
      expiresAt = expires;
      recordedAt = clip.recordedAt;
      this.visible = visible;
      kind = clip.kind;
      fromRelay = clip.fromRelay;
      revision = clip.revision;
      marker = clip.eventTime();
      stats = ReplayStats.forClip(clip);
      filterTotal = !pk && stats != null && stats.total > 0 ? stats.total : clip.archiveTotalLevel;
      ownTotal = save && clip.isOwnRecording() ? clip.archiveTotalLevel : -1;
      ownerName = ownTotal < 0 ? "" : clip.name;
      delivery = fromRelay ? null : clip.unconfirmed ? Delivery.UNCONFIRMED : ownTotal < 0 ? Delivery.LOCAL : Delivery.PRIVATE;
      localPlanes = fromRelay ? null : SavedInstances.encode(clip, base);
      pkKiller = pk ? playerKey(clip.name) : null;
      opponent = clip.sharedNames.get(0);
      if (!fromRelay && !pk) broadcastOpponent = ReplayNames.player(clip.killer);
    }

    void attach(RealViewPacket view) {
      if (!fromRelay || view.base != data) throw new IllegalArgumentException();
      packet = view;
    }

    byte[] playbackPov() { return packet == null ? localPov : packet.companion; }
    byte[] playbackScene() { return packet == null ? localPlanes : packet.scene; }

    void confirmOpponent(String name) {
      String valid = ReplayNames.player(name);
      if (opponentChecked && (broadcastOpponent == null || valid == null
          || !playerKey(broadcastOpponent).equals(playerKey(valid)))) valid = null;
      broadcastOpponent = valid;
      opponentChecked = true;
    }

    boolean matches(String name, long at) {
      return player.equals(playerKey(name)) && receivedAt >= at - 15_000 && receivedAt <= at + MAX_CLIP_DELAY_MS;
    }

    int size() {
      return data.length + (playbackPov() == null ? 0 : playbackPov().length)
          + (playbackScene() == null ? 0 : playbackScene().length);
    }
  }

  private final Deque<Death> rows = new ArrayDeque<>();
  private boolean closed;

  synchronized boolean remember(Death d) {
    if (closed) return false;
    rows.removeIf(old -> old.id.equals(d.id));
    rows.addFirst(d);
    int size = rows.stream().mapToInt(Death::size).sum();
    while (rows.size() > 64 || size > 16 << 20) size -= rows.removeLast().size();
    return d.visible;
  }

  synchronized void clear() { rows.clear(); }
  synchronized void close() { closed = true; clear(); }
  synchronized void expire(long now) { rows.removeIf(d -> d.expiresAt <= now); }
  synchronized boolean available() { return rows.stream().anyMatch(d -> d.visible); }

  synchronized List<Death> visibleDeaths(long now) {
    expire(now);
    var list = new ArrayList<>(rows);
    list.removeIf(d -> !d.visible);
    return list;
  }

  synchronized Death get(UUID id, long now) {
    for (Death d : rows) if (d.id.equals(id) && d.expiresAt > now) return d;
    return null;
  }

  Death latest(String name, int revision, long now, Predicate<Death> allowed) {
    for (Death d : visibleDeaths(now))
      if (d.revision == revision && (name == null || d.player.equals(playerKey(name))) && allowed.test(d)) return d;
    return null;
  }

  Death find(String name, long at, int revision, long now) {
    var candidates = visibleDeaths(now);
    candidates.removeIf(d -> d.revision != revision || !d.matches(name, at));
    if (candidates.stream().anyMatch(d -> !d.pk)) candidates.removeIf(d -> d.pk);
    return candidates.size() == 1 ? candidates.get(0) : null;
  }

  void applyNotice(Death copy, long now) {
    if (copy == null || copy.pk) return;
    Death d = get(copy.id, now);
    if (d != null && d != copy && d.opponentChecked && d.marker == copy.marker && d.revision == copy.revision
        && d.sameEvent(copy.player, false, copy.receivedAt)) copy.confirmOpponent(d.broadcastOpponent);
  }
}
