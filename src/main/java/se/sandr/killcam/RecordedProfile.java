package se.sandr.killcam;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** One immutable event card. No dependency on the client's HiscoreSkill enum in the relay. */
final class RecordedProfile {
  final int total, skill, level, kc, rank;
  final String boss;

  RecordedProfile(int total, int skill, int level, String boss, int kc, int rank) {
    this.total = total;
    this.skill = skill; // Skills tab position, or -1 if unavailable
    this.level = level;
    this.boss = boss;
    this.kc = kc;
    this.rank = rank;
  }

  private void validate() throws IOException {
    if (total < 1 || total > 3000 || skill < -1 || skill >= ReplayLevels.COUNT ||
        (skill < 0 ? level != 0 : level < 1 || level > 99) ||
        (boss == null ? kc != 0 || rank != 0 : !boss.matches("[A-Z0-9_]{1,64}") || kc <= 0 || rank <= 0))
      throw new IOException("Invalid event profile");
  }

  byte[] encode() throws IOException {
    validate();
    int length = boss == null ? 0 : boss.length();
    ByteBuffer out = ByteBuffer.allocate(5 + (length == 0 ? 0 : length + 8));
    out.putShort((short)total).put((byte)skill).put((byte)level).put((byte)length);
    if (boss != null) out.put(boss.getBytes(StandardCharsets.US_ASCII)).putInt(kc).putInt(rank);
    return out.array();
  }

  static RecordedProfile read(ByteBuffer input) throws IOException {
    if (input.remaining() < 5) throw new IOException("Short event profile");
    int total = input.getShort() & 65535, skill = input.get(), level = input.get(), length = input.get() & 255;
    String boss = null;
    int kc = 0, rank = 0;
    if (length != 0) {
      if (length > 64 || input.remaining() < length + 8) throw new IOException("Bad boss entry");
      byte[] name = new byte[length];
      input.get(name);
      boss = new String(name, StandardCharsets.US_ASCII);
      kc = input.getInt();
      rank = input.getInt();
    }
    RecordedProfile profile = new RecordedProfile(total, skill, level, boss, kc, rank);
    profile.validate();
    return profile;
  }
}
