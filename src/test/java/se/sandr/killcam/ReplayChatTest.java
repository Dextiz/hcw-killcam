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
        assertEquals(false,a[4]); // Local display must not post a new game event.
        var node = new Node();
        node.id=log.size();
        node.value=(String)a[2];
        log.add(node);
        return node.node;
      });
  private final ReplayChat chat = new ReplayChat();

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

  @Test public void oneLineWaitsForUploadAndRecoversIfLateWithoutFeedingTheRecorder() {
    chat.announcement(client,NOTICE,0);
    chat.announcement(client,NOTICE,100);
    chat.tick(client,19999);
    assertEquals(1,log.size());
    assertEquals("[HCW] "+LINE,DeathBroadcast.plain(log.get(0).value));
    assertNull(DeathBroadcast.announcement(new ChatMessage(null,ChatMessageType.GAMEMESSAGE,"",log.get(0).value,"",TIME)));
    chat.tick(client,20000);
    assertTrue(log.get(0).value.contains("No Kill Cam available yet."));
    var entry=entry(25000,false);
    chat.ready(client,entry);
    chat.ready(client,entry);
    chat.ready(client,entry(26000,true));
    assertEquals(2,log.size());
    assertFalse(log.get(0).value.contains("available yet"));
    String button=log.get(1).value;
    assertEquals("New Kill Cam for Example - Click to play",DeathBroadcast.plain(button));
    assertEquals(entry.id,chat.match("[17:09:10] "+button,30000));
    assertNull(chat.match(button,3600000));
    log.get(1).id++;
    assertNull(chat.match(button,31000));
    chat.clear();
    assertNull(chat.match(button,31000));
  }

  @Test public void eitherOrderWorksAndRecycledNodesAreNeverOverwritten() {
    var entry=entry(1200,true);
    chat.ready(client,entry);
    chat.announcement(client,NOTICE,1300);
    chat.tick(client,25000);
    assertEquals(2,log.size());
    assertFalse(log.get(1).value.contains("available yet"));
    assertEquals(entry.id, chat.match(log.get(0).value,25000));
    chat.clear();
    chat.announcement(client,NOTICE,0);
    log.get(2).id++;
    log.get(2).value="Unrelated game message";
    chat.tick(client,25000);
    assertEquals("Unrelated game message",log.get(2).value);
  }
}
