package se.sandr.killcam;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only the two public HCW game-message layouts. No free-form chat, formatting or replay data. */
final class HcwNotice {
  static final String HEADER = "HCW-Announcements";
  static final String OFFER = "report-v1";
  static final String LEASE = OFFER + " ";
  static final String TYPE = "application/vnd.hcw.announcement";
  static final int LIMIT = 208;
  static final String QUERY = "announcement=1";
  private static final String PLAYER = "([A-Za-z0-9 _-]{1,12})";
  private static final String LEVEL = " ?\\(([0-9]{1,4}|[0-9](?:\\.[0-9]{1,2})?[kK])\\)";
  private static final String AREA = " in [A-Za-z0-9][A-Za-z0-9 &'(),:/-]{0,63}\\.?";
  private static final String HIT = "(?:an? )?[0-9]{1,4} damage hit";
  private static final Pattern NAMED = Pattern.compile(
      "[A-Za-z0-9][A-Za-z0-9 &'(),-]{0,79} killed " + PLAYER + LEVEL + " with " + HIT + AREA);
  private static final Pattern UNNAMED = Pattern.compile(
      PLAYER + LEVEL + " was killed(?: by " + HIT + ")?" + AREA);

  final String text, victim;
  final int timestamp;
  private HcwNotice(String text, String victim, int timestamp) {
    this.text = text;
    this.victim = victim;
    this.timestamp = timestamp;
  }

  static HcwNotice parse(String line, int seconds) {
    if (line == null || seconds <= 0 || line.length() > LIMIT - 11) return null;
    Matcher match = NAMED.matcher(line);
    if (!match.matches()) {
      match = UNNAMED.matcher(line);
      if (!match.matches()) return null;
    }
    String victim = match.group(1).strip();
    return victim.isEmpty() ? null : new HcwNotice(line, victim, seconds);
  }

  // Ignore differences in the game's rendering of character spaces and case.
  String key() {
    return text.replace('_', ' ').toLowerCase(java.util.Locale.ROOT);
  }

  byte[] bytes() {
    return (Integer.toString(timestamp) + "\n" + text).getBytes(StandardCharsets.US_ASCII);
  }

  static HcwNotice read(byte[] packet, long nowMillis, int maxAge) {
    if (packet == null || packet.length <= 11 || packet.length > LIMIT || packet[10] != '\n') return null;
    String value = new String(packet, StandardCharsets.US_ASCII);
    for (int i=0; i<10; i++) if (value.charAt(i) < '0' || value.charAt(i) > '9') return null;
    long sent = Long.parseLong(value.substring(0,10));
    long age = nowMillis / 1000 - sent;
    if (sent > Integer.MAX_VALUE || age < -15 || age > maxAge) return null;
    return parse(value.substring(11), (int) sent);
  }
}
