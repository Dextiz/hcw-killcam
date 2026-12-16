package se.sandr.killcam;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.zip.CRC32;

/** Local-only fighter and NPC projectile selection for a later Share. No other names are persisted. */
final class SavedTracks {
  private static final byte OTHER = -1, NPC = -2;
  static final int LIMIT = Integer.BYTES + ReplayCrowd.MAX_SNAPSHOTS * ReplayCrowd.PLAYER_LIMIT
      + ReplayCrowd.MAX_SHOTS;

  private SavedTracks() {}

  // Rich recordings preserve order. Personal deaths only need one flag per projectile.
  // Keep the original player and projectile slots for PKs.
  static byte[] encode(ReplayClip clip, byte[] replay) {
    Map<String, Integer> fighters = clip.pkVictim == null ? Map.of() : ReplayCodec.pvpFighters(clip);
    ByteBuffer out = ByteBuffer.allocate(size(clip));
    out.position(Integer.BYTES);
    if (clip.pkVictim != null) {
      for (var frame : clip.crowd.frames) {
        for (var member : frame.members) {
          if (member.model < 0) out.put(slot(fighters, clip.combatants.get(member.key)));
        }
      }
    }
    for (var shot : clip.crowd.shots) {
      out.put(shot.npcShot ? NPC : slot(fighters, shot.combatant));
    }
    out.putInt(0, checksum(replay, out.array()));
    return out.array();
  }

  private static int size(ReplayClip clip) {
    int length = Integer.BYTES + clip.crowd.shots.size();
    if (clip.pkVictim == null) return length;
    for (var frame : clip.crowd.frames)
      for (var member : frame.members) if (member.model < 0) length++;
    return length;
  }

  private static int checksum(byte[] replay, byte[] selection) {
    CRC32 crc = new CRC32();
    crc.update(replay);
    crc.update(selection, Integer.BYTES, selection.length - Integer.BYTES);
    return (int) crc.getValue();
  }

  private static byte slot(Map<String, Integer> fighters, String name) {
    if (name == null) return OTHER;
    Integer slot = fighters.get(RecentDeaths.playerKey(name));
    return slot == null ? OTHER : slot.byteValue();
  }

  static void restore(ReplayClip clip, byte[] replay, byte[] selection) throws IOException {
    ByteBuffer in = ByteBuffer.wrap(selection);
    if (selection.length != size(clip) || in.getInt() != checksum(replay, selection))
      throw new IOException("Saved tracks do not match this replay");
    // Only the victim's name is needed for matching. Other fighters get opaque local keys.
    String[] fighters = new String[clip.pkVictim == null ? 0 : ReplayCrowd.PLAYER_LIMIT];
    if (clip.pkVictim != null) {
      fighters[0] = RecentDeaths.playerKey(clip.pkVictim);
      for (int i = 1; i < fighters.length; i++) fighters[i] = "#" + i;
      for (var frame : clip.crowd.frames) {
        for (var member : frame.members) {
          if (member.model >= 0) continue;
          String fighter = fighter(fighters, in.get());
          if (fighter != null) clip.combatants.put(member.key, fighter);
        }
      }
    }
    var shots = clip.crowd.shots;
    for (int i = 0; i < shots.size(); i++) {
      byte slot = in.get();
      if (slot == OTHER) continue;
      var s = shots.get(i);
      shots.set(i, new ReplayCrowd.Shot(s.time, s.effect, s.delay, s.duration,
          s.fromX, s.fromY, s.toX, s.toY, slot == NPC ? null : fighter(fighters, slot), slot == NPC));
    }
  }

  private static String fighter(String[] fighters, byte slot) throws IOException {
    if (slot == OTHER) return null;
    if (slot < 0 || slot >= fighters.length) throw new IOException("Invalid PK fighter");
    return fighters[slot];
  }
}
