package se.sandr.killcam;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.MessageNode;

/** Client thread only. One row can receive the public notice and the play link in either order. */
final class ReplayChat {
  private static final long WAIT_FOR_UPLOAD = 20_000;
  private static final long MATCH_WINDOW = 90_000;
  private static final int CAP = 100;
  private static final String NONE = " <col=808080>No Kill Cam available yet.</col>";
  private static final String PLAY = " <col=0088cc>Click to play</col>";
  private final Deque<Row> rows = new ArrayDeque<>();

  // Keep the chat node identity and replay ID, never the replay bytes.
  private static final class Row {
    final String player;
    final MessageNode node;
    final int nodeId;
    String message;
    String announcement;
    long broadcast, created;
    boolean missing;
    UUID id;
    long received, expires;
    int kind = ReplayDetails.HCW;
    String pkKiller;
    String suffix = "";

    Row(String player, MessageNode node, String message) {
      this.player = player;
      this.node = node;
      this.nodeId = node.getId();
      this.message = message;
    }

    boolean present() {
      return node.getId() == nodeId && message.equals(node.getValue());
    }

    void update(Client client, String replacement) {
      if (message.equals(replacement) || !present()) return;
      if (message.equals(node.getRuneLiteFormatMessage())) node.setRuneLiteFormatMessage(replacement);
      node.setValue(replacement);
      message = replacement;
      client.refreshChat();
    }

    static boolean sameEvent(long receivedAt, long broadcastAt) {
      long delay = receivedAt - broadcastAt;
      return delay >= -15_000 && delay <= MATCH_WINDOW;
    }

    void attach(RecentDeaths.Death entry, String suffix) {
      id = entry.id;
      received = entry.receivedAt;
      expires = entry.expiresAt;
      kind = entry.kind;
      pkKiller = entry.pkKiller;
      this.suffix = suffix;
    }
  }

  private Row add(Client client, String player, String message) {
    MessageNode node = client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", message, null, false);
    if (node == null) return null;
    Row row = new Row(player, node, message);
    if (rows.size() >= CAP) rows.removeFirst();
    rows.addLast(row);
    return row;
  }

  void announcement(Client client, HcwNotice notice, long now) {
    String key = RecentDeaths.playerKey(notice.victim);
    long broadcast = notice.timestamp * 1000L;
    String killer = DeathBroadcast.killer(notice.text);
    if (killer != null) killer = RecentDeaths.playerKey(killer);
    Row row = null;
    for (Row candidate : rows) {
      if (candidate.kind != ReplayDetails.HCW || !candidate.player.equals(key)) continue;
      if (candidate.announcement != null) {
        if (Math.abs(broadcast - candidate.broadcast) <= MATCH_WINDOW) return;
      } else if (Row.sameEvent(candidate.received, broadcast)) {
        row = candidate;
      }
    }
    String message = "<col=ef6b15>[HCW] " + notice.text + "</col>";
    if (row == null) row = add(client, key, message);
    if (row == null) return;
    row.announcement = message;
    row.broadcast = broadcast;
    row.created = now;
    // A generic link can arrive before the announcement. Don't present an unmatched
    // killer's perspective as the game-announced fight, or add a second chat row.
    if (row.id != null && row.pkKiller != null && !row.pkKiller.equals(killer)) {
      row.id = null;
      row.update(client, message);
    }
    if (row.id != null) row.update(client, message + row.suffix + PLAY);
    else row.pkKiller = killer;
  }

  void ready(Client client, RecentDeaths.Death entry) {
    String name = ReplayNames.player(entry.displayName);
    if (name == null) return;
    int count = 1;
    Row pending = null;
    for (Row row : rows) {
      if (entry.id.equals(row.id)) return;
      if (!row.player.equals(entry.player)) continue;
      if (row.kind == ReplayDetails.HCW && entry.kind == row.kind) {
        if (row.id != null && Math.abs(entry.receivedAt - row.received) <= MATCH_WINDOW) return;
        if (row.id == null && Row.sameEvent(entry.receivedAt, row.broadcast)) {
          if (entry.pkKiller != null && !entry.pkKiller.equals(row.pkKiller)) return;
          pending = row;
        }
      }
      if (row.id != null) count++;
    }
    String suffix = count > 1 ? " #" + count : "";
    if (pending != null && pending.present()) {
      pending.attach(entry, suffix);
      pending.update(client, pending.announcement + suffix + PLAY);
      return;
    }
    String message = "<col=ef6b15>New Kill Cam</col> for " + name + suffix + " -" + PLAY;
    Row link = add(client, entry.player, message);
    if (link != null) link.attach(entry, suffix);
  }

  UUID match(String rendered, long now) {
    if (rows.isEmpty() || rendered == null || !rendered.contains("Click to play")) return null;
    String plain = DeathBroadcast.plain(rendered);
    for (Row row : rows)
      if (row.id != null && row.expires > now && row.present()
          && DeathBroadcast.plain(row.message).equals(plain)) return row.id;
    return null;
  }

  void tick(Client client, long now) {
    rows.removeIf(row -> row.id != null ? row.expires <= now : now - row.created > MATCH_WINDOW);
    for (Row row : rows) {
      if (row.id == null && !row.missing && now - row.created >= WAIT_FOR_UPLOAD) {
        row.missing = true;
        row.update(client, row.announcement + NONE);
      }
    }
  }

  void stopAnnouncements() { rows.removeIf(row -> row.id == null); }
  void clear() { rows.clear(); }
}
