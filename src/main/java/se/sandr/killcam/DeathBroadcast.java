package se.sandr.killcam;

import java.util.regex.Pattern;
import net.runelite.api.*;
import net.runelite.api.events.ChatMessage;
import net.runelite.client.util.Text;

final class DeathBroadcast {
  private static final String NAME = "([a-z0-9 _-]{1,12})";
  private static final String LEVEL = "\\s*\\((\\d{1,4}|\\d(?:\\.\\d{1,2})?k)\\)";
  private static final Pattern NAMED_KILLER = Pattern.compile(
      "^(.{1,80}?) killed " + NAME + LEVEL + " with (?:a |an )?\\d+ damage hit in \\S[^\\r\\n]*$",
      Pattern.CASE_INSENSITIVE);
  private static final Pattern KILLED = Pattern.compile(
      "^" + NAME + LEVEL + " was killed(?:[ .!].*)?$", Pattern.CASE_INSENSITIVE);
  private static final Pattern PREFIX = Pattern.compile(
      "^(?:\\[?\\d{1,2}:\\d{2}(?::\\d{2})?\\]?\\s+)?(?:@mes_hl_ora@\\s*)?", Pattern.CASE_INSENSITIVE);

  static String plain(String line) {
    return line == null ? "" : PREFIX.matcher(Text.removeTags(line).replace('\u00a0', ' ').strip()).replaceFirst("");
  }

  static String player(String plainLine) {
    Death death = parse(plainLine);
    return death == null ? null : death.player;
  }

  static String killer(String plainLine) {
    Death death = parse(plainLine);
    return death == null ? null : death.killer;
  }

  static Death parse(String plainLine) {
    var named = NAMED_KILLER.matcher(plainLine);
    if (named.matches()) {
      String killer = named.group(1).strip();
      return new Death(named.group(2).strip(), ReplayNames.valid(killer) ? killer : null, named.group(3));
    }
    var killed = KILLED.matcher(plainLine);
    return killed.matches() ? new Death(killed.group(1).strip(), null, killed.group(2)) : null;
  }

  static final class Death {
    final String player, killer;
    final int totalLevel;

    Death(String player, String killer, String total) {
      this.player = player;
      this.killer = killer;
      totalLevel = total.matches("[0-9]+") ? Integer.parseInt(total) : 0;
    }

    boolean killedBy(String playerName) {
      return killer != null && playerName != null
          && RecentDeaths.playerKey(killer).equals(RecentDeaths.playerKey(playerName));
    }
  }

  static String announcement(ChatMessage event) { return announcement(event, false); }

  private static String announcement(ChatMessage event, boolean publicOnly) {
    if (event.getTimestamp() <= 0) return null;
    var type = event.getType();
    if (type != ChatMessageType.BROADCAST && type != ChatMessageType.GAMEMESSAGE) return null;
    if (publicOnly || type == ChatMessageType.GAMEMESSAGE) {
      String name = event.getName(), sender = event.getSender();
      if (name != null && !name.isBlank() || sender != null && !sender.isBlank()) return null;
    }
    String line = plain(event.getMessage());
    return line.startsWith("[HCW] ") || line.startsWith("New Kill Cam for ") ? null : line;
  }

  static boolean fresh(ChatMessage event, long nowMillis) {
    return Math.abs(nowMillis / 1000 - event.getTimestamp()) <= 15;
  }

  static HcwNotice publicNotice(ChatMessage event, long nowMillis) {
    if (event == null || !fresh(event, nowMillis)) return null;
    String line = announcement(event, true);
    if (line == null || line.isEmpty()) return null;
    int split = line.indexOf(" killed ");
    if (split > 0 && split <= 12 && line.indexOf('_') >= 0)
      line = line.substring(0,split).replace('_',' ').strip() + line.substring(split);
    return HcwNotice.parse(line, event.getTimestamp());
  }

  static RecentDeaths.Death matching(String renderedLine, ChatLineBuffer broadcasts, ReplayEngine engine,
      int revision) {
    if (broadcasts == null) return null;
    String line = plain(renderedLine);
    String name = player(line);
    if (name == null) return null;
    MessageNode selected = null;
    var messages = broadcasts.getLines();
    for (MessageNode message : messages) {
      if (message == null || (!line.equals(plain(message.getValue()))
          && !line.equals(plain(message.getRuneLiteFormatMessage())))) continue;
      if (selected != null) return null;
      selected = message;
    }
    if (selected == null || selected.getTimestamp() <= 0) return null;
    RecentDeaths.Death death = engine.findDeath(name, selected.getTimestamp() * 1000L, revision);
    if (death == null) return null;
    for (MessageNode message : messages) {
      if (message == null || message == selected) continue;
      String other = player(plain(message.getValue()));
      if (other != null && death.matches(other, message.getTimestamp() * 1000L)) return null;
    }
    return death;
  }
}
