package se.sandr.killcam;

import java.io.*;
import java.util.*;
import net.runelite.client.util.Filepath;
import static java.nio.file.StandardCopyOption.*;
import static se.sandr.killcam.ReplayCodec.check;
import se.sandr.killcam.FavoriteReplays.Entry;
import se.sandr.killcam.RecentDeaths.Delivery;

@lombok.RequiredArgsConstructor
final class ReplayFiles {
  private final KillCamRuntime.PluginDirectory root;

  static class Identity {
    final UUID id;
    final long receivedAt;
    final boolean pk;
    final String displayName, player;

    Identity(UUID id, long at, boolean pk, String name) {
      this.id = id;
      receivedAt = at;
      this.pk = pk;
      displayName = name;
      player = RecentDeaths.playerKey(name);
    }

    boolean sameEvent(String name, boolean kill, long at) {
      return pk == kill && player.equals(RecentDeaths.playerKey(name))
          && Math.abs(receivedAt - at) <= RecentDeaths.MAX_CLIP_DELAY_MS;
    }
  }

  private Filepath folder() throws IOException {
    var path = root.get().joinSegment("history-v1");
    path.createDirectories();
    return path;
  }

  private static Entry header(DataInputStream in, UUID id) throws IOException {
    check(in.readInt() == 0x48434d31, "Unknown replay");
    long at = in.readLong();
    boolean pk = in.readBoolean();
    String player = in.readUTF(), owner = in.readUTF(), state = in.readUTF();
    check(at > 0 && at <= Long.MAX_VALUE - ReplayNames.WEEK_MS && ReplayNames.player(player) != null
        && (owner.isEmpty() || ReplayNames.player(owner) != null), "Bad metadata");
    return new Entry(id, at, pk, player, owner, state.isEmpty() ? null : Delivery.valueOf(state),
        in.readInt(), in.readInt(), in.readInt());
  }

  private static DataInputStream input(Filepath file) throws IOException {
    return new DataInputStream(new BufferedInputStream(file.openInputStream()));
  }

  synchronized List<Entry> list(long now) throws IOException {
    var dir = folder();
    var entries = new ArrayList<Entry>();
    try (var stream = dir.walk(1)) {
      for (var it = stream.iterator(); it.hasNext();) {
        var file = it.next();
        String name = file.getFileName();
        if (!name.endsWith(".clip")) continue;
        try {
          UUID id = UUID.fromString(name.substring(0, name.length() - 5));
          Entry e;
          try (var in = input(file)) { e = header(in, id); }
          e.star = dir.joinSegment(id + ".star").isFile();
          var seen = dir.joinSegment(id + ".seen");
          e.seen = seen.isFile();
          if (e.fromRelay && !e.star && e.receivedAt + ReplayNames.WEEK_MS <= now) {
            file.deleteIfExists();
            seen.deleteIfExists();
          } else entries.add(e);
        } catch (IllegalArgumentException | IOException ignored) {
          // A damaged record must not hide intact recordings.
        }
      }
    }
    return entries;
  }

  synchronized void mark(UUID id, String suffix, boolean on) throws IOException {
    var dir = folder();
    var marker = dir.joinSegment(id + suffix);
    if (!on) marker.deleteIfExists();
    else if (dir.joinSegment(id + ".clip").isFile()) marker.write(new byte[0]);
  }

  synchronized void write(Entry e, byte[]... parts) throws IOException {
    var dir = folder();
    var temp = dir.createTempFile("replay", ".tmp");
    var file = dir.joinSegment(e.id + ".clip");
    try {
      try (var out = new DataOutputStream(new BufferedOutputStream(temp.openOutputStream()))) {
        out.writeInt(0x48434d31);
        out.writeLong(e.receivedAt);
        out.writeBoolean(e.pk);
        out.writeUTF(e.displayName);
        out.writeUTF(e.ownerName);
        out.writeUTF(e.fromRelay ? "" : e.delivery.name());
        out.writeInt(e.kind);
        out.writeInt(e.revision);
        out.writeInt(e.total);
        for (byte[] bytes : parts) {
          out.writeInt(bytes == null ? 0 : bytes.length);
          if (bytes != null) out.write(bytes);
        }
      }
      try {
        temp.moveTo(file, ATOMIC_MOVE, REPLACE_EXISTING);
      } catch (java.nio.file.AtomicMoveNotSupportedException unavailable) {
        temp.moveTo(file, REPLACE_EXISTING);
      }
    } finally {
      temp.deleteIfExists();
    }
  }

  private static byte[] read(DataInputStream in, int bound) throws IOException {
    int length = in.readInt();
    check(length >= 0 && length <= bound, "Invalid replay size");
    if (length == 0) return null;
    byte[] bytes = new byte[length];
    in.readFully(bytes);
    return bytes;
  }

  synchronized byte[][] load(Entry e) throws IOException {
    try (var in = input(folder().joinSegment(e.id + ".clip"))) {
      Entry h = header(in, e.id);
      check(e.receivedAt == h.receivedAt && e.delivery == h.delivery && e.ownerName.equals(h.ownerName)
          && e.revision == h.revision && e.total == h.total && e.pk == h.pk
          && e.displayName.equals(h.displayName) && e.kind == h.kind, "Replay changed");
      byte[] base = read(in, ReplayCodec.LOCAL_LIMIT);
      check(base != null && base.length >= 2, "Missing replay");
      return new byte[][]{base, read(in, PovTrack.MAX_FILE), read(in, SavedInstances.LIMIT)};
    } catch (IllegalArgumentException invalid) {
      throw new IOException(invalid);
    }
  }
}
