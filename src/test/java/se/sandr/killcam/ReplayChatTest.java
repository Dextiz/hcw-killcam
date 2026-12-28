package se.sandr.killcam;

import static org.junit.Assert.*;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.MessageNode;
import net.runelite.api.events.ChatMessage;
import org.junit.Test;

public class ReplayChatTest {
  private static final String LINE = "Ket-Zek killed Example(1k) with a 45 damage hit in Karamja.";
  private static final int TIME = 1_798_000_000;
  private static final long NOW = TIME * 1000L;
  private static final HcwNotice NOTICE = HcwNotice.parse(LINE,TIME);

  private static final class Node {
    String value;
    int id;
    final MessageNode node = (MessageNode) Proxy.newProxyInstance(MessageNode.class.getClassLoader(),
        new Class<?>[]{MessageNode.class},(p,m,a)-> {
          switch(m.getName()) {
            case "getId": return id;
            case "getValue": return value;
            case "getRuneLiteFormatMessage": return null;
            case "setValue": value=(String)a[0]; return null;
            default: throw new AssertionError(m.getName());
          }
        });
  }

  private final List<Node> log = new ArrayList<>();
  private final Client client = (Client)Proxy.newProxyInstance(Client.class.getClassLoader(),
      new Class<?>[]{Client.class},(p,m,a)->{
        if ("refreshChat".equals(m.getName())) return null;
        assertEquals("addChatMessage",m.getName());
        assertEquals(ChatMessageType.GAMEMESSAGE,a[0]);
        assertEquals(false,a[4]);
        var node = new Node();
        node.id=log.size();
        node.value=(String)a[2];
        log.add(node);
        return node.node;
      });
  private final ReplayChat chat = new ReplayChat();

  @Test public void twoOfflineDeathsCloseTogetherHaveSeparatePlayLinks() {
    var first = entry(0, false);
    var next = entry(8000, false);
    first.pairedPreview = next.pairedPreview = true;
    chat.ready(client, first);
    chat.ready(client, first);
    chat.ready(client, next);
    assertEquals(2, log.size());
    assertTrue(log.get(0).value.contains("HCW Test"));
    assertEquals(first.id, chat.match(log.get(0).value, 1));
    assertEquals(next.id, chat.match(log.get(1).value, 1));
  }

  private static RecentDeaths.Death entry(long delay, boolean pk) {
    var clip = ReplayFixture.clip(243);
    if(pk) clip.pkVictim="Example";
    else clip.name="Example";
    return new RecentDeaths.Death(UUID.randomUUID(),clip,new byte[]{1},NOW+delay,3_600_000,true);
  }

  @Test public void acceptsOnlyBoundedPublicGameLines() {
    assertFalse(new KillCamConfig(){}.hcwAnnouncements());
    for (String line : new String[]{LINE,"Dust devil killed ohKroze(1.7k) with a 1 damage hit in Kourend & Kebos.",
        "Mega Hard(1.6k) was killed by a 14 damage hit in The Kharidian Desert.",
        "Dextiz killed Mega Hard(1.7k) with a 4 damage hit in the Wilderness.",
        "Example(975) was killed in Varlamore.","Example(1.67K) was killed by an 8 damage hit in Mor Ul Rek."}) {
      var n = HcwNotice.parse(line,TIME);
      assertNotNull(line,n);
      assertEquals(line,HcwNotice.read(n.bytes(),NOW+15_000,15).text);
      assertEquals(n.victim,DeathBroadcast.player(n.text));
      assertNull(HcwNotice.read(n.bytes(),NOW+16_000,15));
      assertNull(HcwNotice.read(n.bytes(),NOW-16_000,15));
    }
    for (String bad : new String[]{null, "Oh dear, you are dead!", "Private message", LINE+"<img=1>",
        LINE+"\nother","[HCW] "+LINE, "User: "+LINE, "a".repeat(220), "Example(1k) was killed in <col=123>."})
      assertNull(bad,HcwNotice.parse(bad,TIME));
    assertNull(HcwNotice.read(new byte[209],NOW,15));
  }

  @Test public void forwardingNeverAcceptsChatOrOldMessagesAndOnlyIncludesTheGameLine() {
    String pk="Clip_Tester killed Mega_Hard(1.7k) with a 37 damage hit in the Wilderness.";
    for (ChatMessageType type : new ChatMessageType[]{ChatMessageType.BROADCAST,ChatMessageType.GAMEMESSAGE}) {
      var notice = DeathBroadcast.publicNotice(new ChatMessage(null,type,"","<col=ef6b15>"+pk+"</col>","",TIME), NOW);
      assertNotNull(notice);
      assertEquals(pk.replace("Clip_Tester","Clip Tester"),notice.text);
      assertNull(DeathBroadcast.publicNotice(new ChatMessage(null,type,"Sender",pk,"",TIME), NOW));
      assertNull(DeathBroadcast.publicNotice(new ChatMessage(null,type,"",pk,"Someone",TIME), NOW));
      assertNull(DeathBroadcast.publicNotice(new ChatMessage(null,type,"",pk,"",TIME-16), NOW));
      assertNull(DeathBroadcast.publicNotice(new ChatMessage(null,type,"",pk,"",TIME+16), NOW));
      assertNull(DeathBroadcast.publicNotice(new ChatMessage(null,type,"","[HCW] "+pk,"",TIME), NOW));
      assertNull(DeathBroadcast.publicNotice(new ChatMessage(null,type,"","Just a normal chat message","",TIME), NOW));
    }
    for (var type : ChatMessageType.values()) {
      if (type != ChatMessageType.BROADCAST && type != ChatMessageType.GAMEMESSAGE)
        assertNull(DeathBroadcast.publicNotice(new ChatMessage(null,type,"",pk,"",TIME), NOW));
    }
  }

  @Test public void aStandaloneNoticeStaysUnchangedEvenAfterTheMatchingWindow() {
    chat.announcement(client, NOTICE, 0);
    String original = log.get(0).value;
    assertEquals("<col=803400>[HCW] " + LINE + "</col>", original);
    for (long time : new long[]{20_000, 89_999, 90_000, 90_001, 600_000}) {
      chat.expire(time);
      assertEquals(1, log.size());
      assertEquals(original, log.get(0).value);
      assertNull(chat.match(original, time));
    }
  }

  @Test public void lateReplayAddsOnlyThePlayLinkWithoutFeedingTheRecorder() {
    chat.announcement(client,NOTICE,0);
    chat.announcement(client,NOTICE,100);
    chat.expire(19999);
    assertEquals(1,log.size());
    assertEquals("[HCW] "+LINE,DeathBroadcast.plain(log.get(0).value));
    assertNull(DeathBroadcast.announcement(new ChatMessage(null,ChatMessageType.GAMEMESSAGE,"",log.get(0).value,"",TIME)));
    chat.expire(20000);
    assertEquals("[HCW] "+LINE,DeathBroadcast.plain(log.get(0).value));
    var entry=entry(25000,false);
    chat.ready(client,entry);
    chat.ready(client,entry);
    chat.ready(client,entry(26000,true));
    assertEquals(1,log.size());
    String button=log.get(0).value;
    assertEquals("[HCW] "+LINE+" Click to play",DeathBroadcast.plain(button));
    assertEquals(entry.id,chat.match("[17:09:10] "+button,30000));
    assertNull(chat.match(button,3600000));
    log.get(0).id++;
    assertNull(chat.match(button,31000));
    chat.clear();
    assertNull(chat.match(button,31000));
  }

  @Test public void eitherOrderWorksAndRecycledNodesAreNeverOverwritten() {
    var entry=entry(1200,false);
    chat.ready(client,entry);
    assertEquals("New Kill Cam for Example - Click to play",DeathBroadcast.plain(log.get(0).value));
    chat.announcement(client,NOTICE,1300);
    chat.announcement(client,NOTICE,1500);
    chat.expire(25000);
    assertEquals(1,log.size());
    assertEquals("[HCW] "+LINE+" Click to play",DeathBroadcast.plain(log.get(0).value));
    assertEquals(entry.id, chat.match(log.get(0).value,25000));
    chat.clear();
    chat.announcement(client,NOTICE,0);
    log.get(1).id++;
    log.get(1).value="Unrelated game message";
    chat.expire(25000);
    assertEquals("Unrelated game message",log.get(1).value);
  }

  @Test public void formattingCanChangeButARecycledOrReplacedNodeCannotPlay() {
    var entry = entry(1200,false);
    chat.ready(client,entry);
    var row = log.get(0);
    String link = row.value;
    row.value = link.replace("0088cc","00ffff").replace(' ', '\u00a0');
    assertEquals(entry.id, chat.match("[17:09:10] " + row.value, 3000));
    row.value = "Another message";
    assertNull(chat.match(link, 3000));
    row.id++;
    row.value = link;
    assertNull(chat.match(link, 3000));
  }

  @Test public void customTimestampsKeepTheExactLinkAndRejectOtherPrefixes() {
    var first = entry(1200,false);
    var second = entry(105000,false);
    chat.ready(client,first);
    chat.ready(client,second);
    String link = log.get(1).value;
    for (String time : new String[]{"[5:42 PM]", "05:42:11 am", "[2026-12-21 17:42]",
        "<col=aaaaaa>[12/21/2026 05:42:11 PM]</col>"}) {
      assertEquals(first.id, chat.match(time + " " + log.get(0).value, 106000));
      assertEquals(second.id, chat.match(time + "\u00a0" + link, 106000));
    }
    for (String prefix : new String[]{"Someone: ", "[5:42 PM] Someone: ", "[2026-12-21 17:42] [Clan] "})
      assertNull(chat.match(prefix + link, 106000));
    log.get(1).id++;
    assertNull(chat.match("[5:42 PM] " + link, 106000));
  }

  @Test public void burstOfDuplicatesForBothPerspectivesLeavesOneClickableRow() {
    var first = entry(5000, false);
    for (int i=0; i<100; i++) {
      chat.announcement(client, HcwNotice.parse(LINE.replace("Example",i%2==0?"Example":"EXAMPLE"), TIME+i%2), i);
      chat.ready(client, first);
      chat.ready(client, entry(5500+i, true));
      chat.ready(client, entry(5600+i, false));
    }
    chat.expire(21000);
    assertEquals(1, log.size());
    assertEquals(first.id, chat.match(log.get(0).value, 21000));
    assertEquals("[HCW] "+LINE+" Click to play", DeathBroadcast.plain(log.get(0).value));
  }

  @Test public void unrelatedAndLaterDeathsRemainSeparateAndNotificationNeverConfirmsLoss() {
    chat.announcement(client,NOTICE,0);
    chat.announcement(client,HcwNotice.parse("Second(901) was killed in Karamja.",TIME),20);
    var one=entry(3000,false);
    chat.ready(client,one);
    chat.expire(21000);
    assertEquals(2,log.size());
    assertEquals("[HCW] Second(901) was killed in Karamja.",DeathBroadcast.plain(log.get(1).value));
    assertNull(chat.match(log.get(1).value,21000));
    assertNull(DeathBroadcast.announcement(new ChatMessage(null,ChatMessageType.GAMEMESSAGE,"",log.get(0).value,"",TIME)));
    chat.expire(100000);
    chat.announcement(client,HcwNotice.parse(LINE.replace("45 damage","12 damage"),TIME+100),100000);
    var two=entry(103000,false);
    chat.ready(client,two);
    assertEquals(3,log.size());
    assertEquals(one.id,chat.match(log.get(0).value,104000));
    assertEquals(two.id,chat.match(log.get(2).value,104000));
  }

  @Test public void normalWorldIronmanReplayWithSameNameIsNotMerged() {
    chat.announcement(client, NOTICE, 0);
    var clip=ReplayFixture.clip(243);
    clip.name="Example";
    clip.kind=ReplayDetails.HCGIM;
    var iron=new RecentDeaths.Death(UUID.randomUUID(),clip,new byte[]{1},NOW+5000,3_600_000,true);
    chat.ready(client,iron);
    chat.expire(21000);
    assertEquals(2,log.size());
    assertEquals("[HCW] "+LINE,DeathBroadcast.plain(log.get(0).value));
    assertEquals(iron.id,chat.match(log.get(1).value,21000));
  }

  @Test public void aDifferentKillerCannotBorrowTheAnnouncementInEitherOrder() {
    for (boolean first : new boolean[]{true,false}) {
      chat.clear();
      log.clear();
      var wrong = entry(1200,true);
      if (first) chat.ready(client, wrong);
      String text = "Correct PK killed Example(1k) with a 10 damage hit in the Wilderness.";
      chat.announcement(client, HcwNotice.parse(text,TIME), 1300);
      if (!first) chat.ready(client, wrong);
      assertEquals(1,log.size());
      assertNull(chat.match(log.get(0).value,1400));
      var clip=ReplayFixture.clip(243);
      clip.pkVictim="Example";
      clip.name="Correct_PK";
      var correct=new RecentDeaths.Death(UUID.randomUUID(),clip,new byte[]{1},NOW+6000,3_600_000,true);
      chat.ready(client, correct);
      assertEquals(1,log.size());
      assertEquals(correct.id,chat.match(log.get(0).value,6200));
    }
  }
}
