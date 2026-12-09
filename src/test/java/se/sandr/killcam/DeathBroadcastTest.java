package se.sandr.killcam;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import net.runelite.api.ChatMessageType;
import net.runelite.api.events.ChatMessage;
import org.junit.Test;

public class DeathBroadcastTest {
  @Test public void recognizesAbbreviatedTotalsInGameDeathText() {
    assertEquals("Example", DeathBroadcast.player(DeathBroadcast.plain(
        "22:47 <col=ef6b15>Example(1.3k) was killed by a 68 damage hit in Varlamore.</col>")));
    assertEquals("Example", DeathBroadcast.player(
        "Slayer killed Example(2.1K) with a 53 damage hit in the Wilderness."));
    assertEquals("Example", DeathBroadcast.player(
        "Ket-Zek killed Example(1k) with a 45 damage hit in Karamja."));
    assertEquals("Example", DeathBroadcast.player("Example(975) was killed in Varlamore."));
    assertNull(DeathBroadcast.player("Example(1.3k) achieved level 99."));
  }

  @Test public void expiresUnmatchedEventsAndUsesEachAnnouncementOnce() {
    var pending = new ReplayAnnouncements<String>();
    assertNull(pending.receive("Example", 100, "expired replay"));
    assertNull(pending.announce("Example", 100, 15_100));
    assertEquals("fresh replay", pending.receive("Example", 15_101, "fresh replay"));
    assertNull(pending.receive("Example", 15_102, "duplicate replay"));
    assertNull(pending.announce("Example", 100, 15_103));
    assertNull(pending.announce("Other", 101, 15_103));
    assertNull(pending.receive("Other", 105_103, "expired announcement"));
    pending.clear();
    assertNull(pending.announce("Other", 102, 105_104));
  }

  @Test public void acceptsTheKaramjaSystemMessageInsteadOfPlayerChat() {
    String text = "Ket-Zek killed Example(1k) with a 45 damage hit in Karamja.";
    assertEquals("Example", DeathBroadcast.announcedPlayer(
        new ChatMessage(null, ChatMessageType.GAMEMESSAGE, "", text, "", 100)));
    assertNull(DeathBroadcast.announcedPlayer(
        new ChatMessage(null, ChatMessageType.GAMEMESSAGE, "Player", text, "", 100)));
    assertNull(DeathBroadcast.announcedPlayer(
        new ChatMessage(null, ChatMessageType.PUBLICCHAT, "Player", text, "", 100)));
  }
}
