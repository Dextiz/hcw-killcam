package se.sandr.killcam;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import se.sandr.killcam.RecentDeaths.Death;

final class DevPair implements ReplayEngine.LocalPair {
  private static final Logger LOG = LoggerFactory.getLogger(DevPair.class);
  private static final long TTL = RecentDeaths.MAX_CLIP_DELAY_MS;
  private final Path dir;
  private final boolean record;
  private final String sender, viewer;
  private long nextSweep;

  static DevPair configured() {
    String root = System.getProperty("hcw.devPairDir");
    String role = System.getProperty("hcw.devPairRole");
    if (root == null || !("record".equals(role) || "watch".equals(role))) return null;
    try {
      Path dir = Path.of(root);
      Path names = dir.resolve("profiles.txt");
      if (!dir.isAbsolute() || !Files.isRegularFile(names, LinkOption.NOFOLLOW_LINKS) || Files.size(names) > 160)
        return null;
      var rows = Files.readAllLines(names);
      if (rows.size() != 2) return null;
      var pair = new DevPair(dir, "record".equals(role), rows.get(0), rows.get(1));
      LOG.info("Offline pair active ({})", role);
      return pair;
    } catch (IOException | RuntimeException e) {
      LOG.warn("Cannot configure offline pair", e);
      return null;
    }
  }

  DevPair(Path dir, boolean record, String sender, String viewer) {
    this.dir = dir;
    this.record = record;
    this.sender = RecentDeaths.playerKey(sender);
    this.viewer = RecentDeaths.playerKey(viewer);
    if (this.sender.equals(this.viewer) || ReplayNames.player(sender) == null || ReplayNames.player(viewer) == null)
      throw new IllegalArgumentException("Expected two different test profiles");
  }

  @Override public void send(ReplayClip clip, Death entry) {
    if (!record || entry.pk || entry.fromRelay || clip.unconfirmed || clip.pkVictim != null
        || !sender.equals(entry.player) || !entry.player.equals(RecentDeaths.playerKey(clip.name))
        || (clip.test && !clip.devDeath && clip.kind != ReplayDetails.HCW)) return;
    try {
      Path pending = Files.createTempFile(dir, "preview-", ".part");
      try {
        try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(pending)))) {
          out.writeUTF(viewer);
          out.writeLong(entry.receivedAt);
          write(out, entry.data);
          write(out, entry.localPlanes);
          write(out, entry.localPov);
        }
        Files.move(pending, dir.resolve(entry.id + ".preview"), StandardCopyOption.ATOMIC_MOVE);
        LOG.info("Offline pair queued a death");
      } finally {
        Files.deleteIfExists(pending);
      }
    } catch (IOException | RuntimeException e) {
      LOG.warn("Offline pair could not queue a death", e);
    }
  }

  @Override public Death poll(String player, int revision, long expiresAt) {
    long now = System.currentTimeMillis();
    if (record) {
      if (now < nextSweep) return null;
      nextSweep = now + 10_000;
    } else if (!viewer.equals(player)) return null;
    try (var pending = Files.newDirectoryStream(dir, "*.preview")) {
      for (Path path : pending) {
        String name = path.getFileName().toString();
        if (!name.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.preview")
            || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
        if (record) {
          try {
            if (Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis() < now - TTL)
              Files.deleteIfExists(path);
          } catch (java.nio.file.NoSuchFileException consumed) {
            continue;
          }
          continue;
        }
        UUID id = UUID.fromString(name.substring(0, 36));
        Death death;
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
          death = read(in, id, revision, expiresAt);
        } catch (IOException | RuntimeException e) {
          LOG.warn("Discarding invalid offline preview", e);
          death = null;
        }
        Files.delete(path);
        if (death != null) {
          LOG.info("Offline pair received a death");
          return death;
        }
      }
    } catch (IOException | RuntimeException e) {
      LOG.warn("Cannot open offline previews", e);
    }
    return null;
  }

  private Death read(DataInputStream in, UUID id, int revision, long expiresAt) throws IOException {
    if (!viewer.equals(in.readUTF())) return null;
    long received = in.readLong(), now = System.currentTimeMillis();
    if (received > now || received < now - TTL) return null;
    byte[] data = read(in, ReplayCodec.LOCAL_LIMIT);
    if (data == null) return null;
    ReplayClip clip = ReplayCodec.decode(data);
    if (clip.revision != revision || clip.pkVictim != null || clip.publicTrack || clip.unconfirmed
        || !sender.equals(RecentDeaths.playerKey(clip.name))) return null;
    byte[] scene = read(in, SavedInstances.LIMIT);
    byte[] pov = read(in, PovTrack.MAX_FILE);
    if (in.read() != -1 || scene != null && !SavedInstances.restore(clip, data, scene)) return null;
    if (pov != null) PovTrack.playable(pov, data);
    clip.kind = ReplayDetails.HCW;
    Death entry = new Death(id, clip, data, received, expiresAt, true);
    entry.pairedPreview = true;
    entry.localPov = pov;
    return entry;
  }

  private static void write(DataOutputStream out, byte[] bytes) throws IOException {
    out.writeInt(bytes == null ? 0 : bytes.length);
    if (bytes != null) out.write(bytes);
  }

  private static byte[] read(DataInputStream in, int max) throws IOException {
    int length = in.readInt();
    if (length == 0) return null;
    if (length < 0 || length > max) throw new IOException("Unexpected preview size");
    byte[] bytes = new byte[length];
    in.readFully(bytes);
    return bytes;
  }
}
