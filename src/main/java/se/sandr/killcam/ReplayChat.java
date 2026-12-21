package se.sandr.killcam;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.MessageNode;

/** Client-thread only. Keep chat node identities and replay IDs, never the replay bytes. */
final class ReplayChat {
  private static final long WAIT_FOR_UPLOAD = 20_000;
  private static final long MATCH_WINDOW = 90_000;
  private static final int CAP = 100;
  private static final String NONE = " <col=808080>No Kill Cam available yet.</col>";
  private final Deque<Link> links = new ArrayDeque<>();
  private final Deque<Line> lines = new ArrayDeque<>();

  private static final class Link {
    final UUID id;
    final String player, text;
    final boolean pk;
    final int kind;
    final long received, expires;
    final MessageNode node;
    final int nodeId;

    Link(RecentDeaths.Death entry, String text, MessageNode node) {
      id = entry.id;
      player = entry.player;
      received = entry.receivedAt;
      expires = entry.expiresAt;
      pk = entry.pk;
      kind = entry.kind;
      this.text = DeathBroadcast.plain(text);
      this.node = node;
      nodeId = node.getId();
    }
  }

  private static final class Line {
    final String player, original;
    final long broadcast, created;
    final MessageNode node;
    final int nodeId;
    boolean ready, missing;

    Line(HcwNotice notice, String original, long now, MessageNode node) {
      player = RecentDeaths.playerKey(notice.victim);
      broadcast = notice.timestamp * 1000L;
      created = now;
      this.original = original;
      this.node = node;
      nodeId = node.getId();
    }

    boolean matches(Link link) {
      long delay = link.received - broadcast;
      return link.kind == ReplayDetails.HCW && player.equals(link.player) && delay >= -15_000 && delay <= MATCH_WINDOW;
    }

    void update(Client client, boolean available) {
      ready = available;
      if (missing == !available || node.getId() != nodeId) return;
      String current = original + (missing ? NONE : "");
      if (!current.equals(node.getValue())) return; // The game's chat buffer reuses nodes.
      missing = !available;
      String replacement = original + (missing ? NONE : "");
      if (current.equals(node.getRuneLiteFormatMessage())) node.setRuneLiteFormatMessage(replacement);
      node.setValue(replacement);
      client.refreshChat();
    }
  }

  void announcement(Client client, HcwNotice notice, long now) {
    String key = RecentDeaths.playerKey(notice.victim);
    for (Line previous : lines)
      if (previous.player.equals(key) && now - previous.created < MATCH_WINDOW) return;
    String message = "<col=ef6b15>[HCW] " + notice.text + "</col>";
    MessageNode node = client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", message, null, false);
    if (node == null) return;
    Line line = new Line(notice,message,now,node);
    for (Link link : links) if (line.matches(link)) line.ready = true;
    if (lines.size() >= CAP) lines.removeFirst();
    lines.addLast(line);
  }

  void ready(Client client, RecentDeaths.Death entry) {
    String name = ReplayNames.player(entry.displayName);
    if (name == null) return;
    int count = 1;
    for (Link link : links) {
      if (link.id.equals(entry.id)) return;
      if (link.player.equals(entry.player)) {
        if (link.kind == ReplayDetails.HCW && entry.kind == link.kind && entry.pk != link.pk
            && Math.abs(entry.receivedAt - link.received) <= MATCH_WINDOW) return;
        count++;
      }
    }
    String suffix = count > 1 ? " #" + count : "";
    String message = "<col=ef6b15>New Kill Cam</col> for " + name + suffix + " - <col=0088cc>Click to play</col>";
    MessageNode node = client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", message, null, false);
    if (node == null) return;
    Link link = new Link(entry,message,node);
    if (links.size() >= CAP) links.removeFirst();
    links.addLast(link);
    if (entry.kind == ReplayDetails.HCW)
      for (Line line : lines) if (line.matches(link)) line.update(client,true);
  }

  UUID match(String rendered, long now) {
    if (links.isEmpty() || rendered == null || !rendered.contains("Click to play")) return null;
    String plain = DeathBroadcast.plain(rendered);
    for (Link link : links)
      if (link.expires > now && link.text.equals(plain) && link.node.getId() == link.nodeId
          && link.text.equals(DeathBroadcast.plain(link.node.getValue()))) return link.id;
    return null;
  }

  void tick(Client client, long now) {
    while (!links.isEmpty() && links.getFirst().expires <= now) links.removeFirst();
    while (!lines.isEmpty() && now - lines.getFirst().created > MATCH_WINDOW) lines.removeFirst();
    for (Line line : lines)
      if (!line.ready && !line.missing && now - line.created >= WAIT_FOR_UPLOAD) line.update(client,false);
  }

  void stopAnnouncements() { lines.clear(); }
  void clear() { links.clear(); lines.clear(); }
}
