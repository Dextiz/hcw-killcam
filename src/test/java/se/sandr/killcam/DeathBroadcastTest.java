package se.sandr.killcam;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import net.runelite.api.ChatMessageType;
import net.runelite.api.events.ChatMessage;
import org.junit.Test;

public class DeathBroadcastTest {
  static final String RAW_LOSS =
      "@mes_hl_ora@Test\u00a0Hero(1.8k) was killed by a 23 damage hit in Misthalin.</col>";

  @Test public void normalizesRawOrangeSystemColourWithoutTrustingChat() {
    String line = RAW_LOSS;
    var raw = new ChatMessage(null, ChatMessageType.GAMEMESSAGE, "", line, "", 100);
    assertEquals("Test Hero", DeathBroadcast.parse(DeathBroadcast.announcement(raw)).player);
    assertTrue(DeathBroadcast.fresh(raw, 101000));
    assertFalse(DeathBroadcast.fresh(raw, 165000));
    assertEquals("Test Hero", DeathBroadcast.parse(DeathBroadcast.announcement(
        new ChatMessage(null, ChatMessageType.BROADCAST, "", "[12:34:56] " + line, "", 100))).player);
    assertEquals(DeathBroadcast.plain(line), DeathBroadcast.plain(line.replace("@mes_hl_ora@", "<col=ff981f>")));
    assertNull(DeathBroadcast.announcement(new ChatMessage(null, ChatMessageType.CLAN_CHAT, "", line, "", 100)));
    assertNull(DeathBroadcast.announcement(new ChatMessage(null, ChatMessageType.PUBLICCHAT, "", line, "", 100)));
    assertNull(DeathBroadcast.announcement(new ChatMessage(null, ChatMessageType.GAMEMESSAGE, "", line, "Other", 100)));
    assertNull(DeathBroadcast.announcement(new ChatMessage(null, ChatMessageType.GAMEMESSAGE, "", line, "", 0)));
    assertNull(DeathBroadcast.player(DeathBroadcast.plain(line.replace("@mes_hl_ora@", "@unknown@"))));
    String pk = "@mes_hl_ora@Rival killed Test\u00a0Hero(1.8k) with a 23 damage hit in the Wilderness.</col>";
    assertEquals("Rival", DeathBroadcast.killer(DeathBroadcast.plain(pk)));
  }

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
    var example = new DeathBroadcast.Death("Example", null, "1000");
    var other = new DeathBroadcast.Death("Other", null, "1000");
    assertNull(pending.receive("Example", null, 100, "expired replay"));
    assertNull(pending.announce(example, 100, 15_100));
    assertEquals("fresh replay", pending.receive("Example", null, 15_101, "fresh replay").replay);
    assertNull(pending.receive("Example", null, 15_102, "duplicate replay"));
    assertNull(pending.announce(example, 100, 15_103));
    assertNull(pending.announce(other, 101, 15_103));
    assertNull(pending.receive("Other", null, 105_103, "expired announcement"));
    pending.clear();
    assertNull(pending.announce(other, 102, 105_104));
  }

  @Test public void requiresBothPlayerNamesForAPkReplayAndUsesOnePerspective() {
    String text = "Dextiz killed Mega Hard(1.7k) with a 4 damage hit in the Wilderness.";
    var death = DeathBroadcast.parse(DeathBroadcast.announcement(
        new ChatMessage(null, ChatMessageType.GAMEMESSAGE, "", text, "", 100)));
    assertEquals("Mega Hard", death.player);
    assertTrue(death.killedBy("dextiz"));
    assertEquals(0, death.totalLevel);
    var exact = DeathBroadcast.parse(DeathBroadcast.announcement(
        new ChatMessage(null, ChatMessageType.GAMEMESSAGE, "", text.replace("1.7k", "1712"), "", 100)));
    assertEquals(1712, exact.totalLevel);
    var pending = new ReplayAnnouncements<String>();
    assertNull(pending.receive("Mega Hard", "Other Player", 100, "wrong killer"));
    assertNull(pending.receive("Mega Hard", null, 101, "victim perspective"));
    assertNull(pending.receive("Mega Hard", "Dextiz", 102, "killer perspective"));
    assertEquals("killer perspective", pending.announce(death, 100, 103).replay);
    assertNull(pending.receive("Mega Hard", null, 104, "duplicate"));
    pending.clear();
    assertNull(pending.announce(death, 100, 200));
    assertNull(pending.receive("Mega Hard", "Other Player", 201, "wrong killer"));
    assertEquals("killer perspective", pending.receive("Mega Hard", "Dextiz", 202, "killer perspective").replay);
  }

  @Test public void acceptsTheKaramjaSystemMessageInsteadOfPlayerChat() {
    String text = "Ket-Zek killed Example(1k) with a 45 damage hit in Karamja.";
    assertEquals("Example", DeathBroadcast.parse(DeathBroadcast.announcement(
        new ChatMessage(null, ChatMessageType.GAMEMESSAGE, "", text, "", 100))).player);
    assertNull(DeathBroadcast.announcement(
        new ChatMessage(null, ChatMessageType.GAMEMESSAGE, "Player", text, "", 100)));
    assertNull(DeathBroadcast.announcement(
        new ChatMessage(null, ChatMessageType.PUBLICCHAT, "Player", text, "", 100)));
  }
}
