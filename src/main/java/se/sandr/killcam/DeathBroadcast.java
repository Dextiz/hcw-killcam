package se.sandr.killcam;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.runelite.api.ChatLineBuffer;
import net.runelite.api.ChatMessageType;
import net.runelite.api.MessageNode;
import net.runelite.api.events.ChatMessage;
import net.runelite.client.util.Text;

/** Matches an actual game broadcast to one local replay. */
final class DeathBroadcast {
  private static final String NAME = "([a-z0-9 _-]{1,12})";
  private static final Pattern PLAYER_NAME = Pattern.compile(NAME, Pattern.CASE_INSENSITIVE);
  private static final String LEVEL = "\\s*\\((\\d{1,4}|\\d(?:\\.\\d{1,2})?k)\\)";
  private static final Pattern NAMED_KILLER = Pattern.compile(
      "^(.{1,80}?) killed " + NAME + LEVEL + " with (?:a |an )?\\d+ damage hit in \\S[^\\r\\n]*$",
      Pattern.CASE_INSENSITIVE);
  private static final Pattern KILLED = Pattern.compile(
      "^" + NAME + LEVEL + " was killed(?:[ .!].*)?$", Pattern.CASE_INSENSITIVE);
  private static final Pattern ORANGE = Pattern.compile("^@mes_hl_ora@\\s*", Pattern.CASE_INSENSITIVE);
  private static final Pattern CHAT_TIME = Pattern.compile("^\\[?\\d{1,2}:\\d{2}(?::\\d{2})?\\]?\\s+");

  static String plain(String line) {
    if (line == null) return "";
    String text = Text.removeTags(line).replace('\u00a0', ' ').strip();
    // RuneLite can expose the game's leading colour token before converting it to a <col> tag.
    text = CHAT_TIME.matcher(text).replaceFirst("");
    return ORANGE.matcher(text).replaceFirst("");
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
    Matcher named = NAMED_KILLER.matcher(plainLine);
    if (named.matches()) {
      String killer = named.group(1).strip();
      return new Death(named.group(2).strip(), PLAYER_NAME.matcher(killer).matches() ? killer : null, named.group(3));
    }
    Matcher killed = KILLED.matcher(plainLine);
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

  static String announcement(ChatMessage event) {
    if (event.getTimestamp() <= 0) return null;
    ChatMessageType type = event.getType();
    if (type != ChatMessageType.BROADCAST && type != ChatMessageType.GAMEMESSAGE) return null;
    String line = plain(event.getMessage());
    // A mirrored notification is display-only, including after chat history is restored.
    if (line.startsWith("[HCW] ") || line.startsWith("New Kill Cam for ")) return null;
    if (type == ChatMessageType.BROADCAST) return line;
    if (type != ChatMessageType.GAMEMESSAGE
        || (event.getName() != null && !event.getName().isBlank())
        || (event.getSender() != null && !event.getSender().isBlank())) return null;
    return line;
  }

  // Replayed chat history must not confirm or display a new loss.
  static boolean fresh(ChatMessage event, long nowMillis) {
    return Math.abs(nowMillis / 1000 - event.getTimestamp()) <= 15;
  }

  static String announcedPlayer(ChatMessage event) {
    String line = announcement(event);
    return line == null ? null : player(line);
  }

  /** Forward only fresh, public system lines. Never send a chat event or its metadata. */
  static HcwNotice publicNotice(ChatMessage event, long nowMillis) {
    if (event == null || !fresh(event, nowMillis)
        || event.getName() != null && !event.getName().isBlank()
        || event.getSender() != null && !event.getSender().isBlank()) return null;
    String line = announcement(event);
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
    MessageNode[] messages = broadcasts.getLines();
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
