package se.sandr.killcam;

import java.io.IOException;
import java.util.*;
import static se.sandr.killcam.ReplayCodec.check;
import se.sandr.killcam.RecentDeaths.*;

@lombok.RequiredArgsConstructor
final class FavoriteReplays {
  final ReplayFiles files;

  static final class Entry extends ReplayFiles.Identity {
    final String ownerName;
    final Delivery delivery;
    final boolean fromRelay;
    final int kind, revision, total;
    boolean star, seen;

    Entry(UUID id, long at, boolean pk, String name, String owner, Delivery state, int kind, int revision, int total) {
      super(id, at, pk, name);
      ownerName = owner;
      delivery = state;
      fromRelay = state == null;
      this.kind = kind;
      this.revision = revision;
      this.total = total;
    }

    boolean shareable() {
      return !ownerName.isEmpty() && (delivery == Delivery.PRIVATE || delivery == Delivery.FAILED);
    }

    Death live(RecentDeaths recent, long now, byte[] base) {
      Death d = recent.get(id, now);
      return d != null && !d.fromRelay && ownerName.equals(d.ownerName) && d.receivedAt == receivedAt
          && Arrays.equals(base, d.data) ? d : null;
    }

    Death replay(FavoriteReplays store) throws IOException {
      check(fromRelay, "Not a download");
      var parts = store.files.load(this);
      var packet = RealViewPacket.saved(parts[0], parts[1], parts[2]);
      var clip = packet.publicClip();
      validate(clip);
      return packet.entry(id, clip, receivedAt, KillCamRuntime.now() + RecentDeaths.RETENTION_MS, true);
    }

    void validate(ReplayClip clip) throws IOException {
      check(pk == (clip.pkVictim != null) && player.equals(RecentDeaths.playerKey(clip.deceased()))
          && kind == clip.kind && revision == clip.revision, "Wrong replay");
      clip.archiveTotalLevel = total;
    }
  }

  Entry save(Death d) throws IOException {
    check(d.fromRelay == (d.delivery == null), "Wrong origin");
    var e = new Entry(d.id, d.receivedAt, d.pk, d.displayName, d.ownerName, d.delivery,
        d.kind, d.revision, d.ownTotal >= 0 ? d.ownTotal : d.filterTotal);
    files.write(e, d.data, d.playbackPov(), d.playbackScene());
    return e;
  }

  Entry updateDelivery(Death d) throws IOException { return save(d); }

  Entry updateOwnDelivery(Entry e, Delivery state) throws IOException {
    synchronized (files) {
      check(e.shareable(), "Not shareable");
      var next = new Entry(e.id, e.receivedAt, e.pk, e.displayName, e.ownerName, state,
          e.kind, e.revision, e.total);
      files.write(next, files.load(e));
      return next;
    }
  }

  @lombok.RequiredArgsConstructor
  static final class Recording {
    final ReplayClip clip;
    final byte[] base;
  }

  Recording decode(Entry e, boolean sharing, boolean camera, boolean scene) throws IOException {
    check(!e.fromRelay && (!sharing || e.shareable()), "Not a private recording");
    var parts = files.load(e);
    var base = parts[0];
    ReplayClip clip = ReplayCodec.decode(base);
    e.validate(clip);
    check(!clip.publicTrack && (!sharing || clip.isOwnRecording() && e.ownerName.equals(clip.name)),
        "Recording ownership changed");
    clip.playedFingerprint = Arrays.hashCode(base);
    if (scene) SavedInstances.restore(clip, base, parts[2]);
    if (camera && parts[1] != null) {
      try {
        clip.pov = PovTrack.playable(parts[1], base);
      } catch (IOException | RuntimeException missing) {
        clip.pov = null;
      }
    }
    return new Recording(clip, base);
  }
}
