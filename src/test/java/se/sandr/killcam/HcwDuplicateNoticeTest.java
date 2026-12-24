package se.sandr.killcam;

import java.lang.reflect.Proxy;
import java.lang.reflect.Method;
import java.util.EnumSet;
import java.util.concurrent.TimeUnit;
import net.runelite.api.*;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.ChatMessage;
import org.junit.Test;
import static org.junit.Assert.*;

/** Actual client event entry points; synthetic capture samples replace only the game scene. */
public class HcwDuplicateNoticeTest {
  private static final String HERO="Test Hero";
  private static void set(KillCamRuntime runtime,String key,Object value) throws Exception {
    var f=KillCamRuntime.class.getDeclaredField(key); f.setAccessible(true); f.set(runtime,value);
  }
  private static DeathConfirmation loss(KillCamRuntime runtime) throws Exception {
    var f=KillCamRuntime.class.getDeclaredField("loss"); f.setAccessible(true); return (DeathConfirmation) f.get(runtime);
  }
  private static Method accepted() {
    try { return KillCamRuntime.class.getDeclaredMethod("acceptedHcwSample",long.class,KillCamRuntime.Sample.class); }
    catch(NoSuchMethodException public120) { return null; }
  }
  private static void accepted(KillCamRuntime runtime, DeathConfirmation loss, long t, KillCamRuntime.Sample sample) throws Exception {
    var method=accepted();
    if(method!=null) method.invoke(runtime,t,sample);
    else if(sample.death) loss.marked(t);
  }
  private static void chat(KillCamRuntime runtime,ChatMessageType type,String line) {
    runtime.onChatMessage(new ChatMessage(null,type,"",line,"",(int)(System.currentTimeMillis()/1000)));
  }
  private static KillCamRuntime.Sample frame(int t,boolean death,int hp) {
    var s=ReplayFixture.sample(t,243); s.name=HERO; s.death=death; s.state.hp=hp; s.rich=true; return s;
  }
  @Test public void delayedDeathChatAndAnnouncementMustUseFirstFight() throws Exception { replay(false,false,false); }
  @Test public void delayedDuplicateActorAndAnnouncementMustUseFirstFight() throws Exception { replay(true,false,false); }
  @Test public void confirmedFirstReplayAndRepeatedAnnouncementMustNotRecordAgain() throws Exception { replay(false,true,false); }

  @Test public void actualNewZeroHpActorAfterRecoveryCanStartSeparateFight() throws Exception { replay(true,false,true); }

  private static void replay(boolean actor,boolean confirmedFirst,boolean secondFatal) throws Exception {
    var runtime=new KillCamRuntime();
    var loss=loss(runtime);
    var player=(Player)Proxy.newProxyInstance(Player.class.getClassLoader(),new Class<?>[]{Player.class},(p,m,a)->{
      switch(m.getName()) { case "getName": return HERO; case "getPlayerComposition":return null; default: throw new AssertionError(m); }
    });
    var client=(Client)Proxy.newProxyInstance(Client.class.getClassLoader(),new Class<?>[]{Client.class},(p,m,a)->{
      switch(m.getName()) {
        case "getLocalPlayer":return player;
        case "getGameState":return GameState.LOGGED_IN;
        case "getWorldType":return EnumSet.of(WorldType.HARDCORE_MAIN);
        case "getWorld":return 300;
        case "getRevision":return 243;
        case "getBoostedSkillLevel":return secondFatal ? 0 : 50; // actual recovered HP unless another fatal event
        default:throw new AssertionError(m);
      }
    });
    var listener=(ReplayEngine.Listener)Proxy.newProxyInstance(ReplayEngine.Listener.class.getClassLoader(),new Class<?>[]{ReplayEngine.Listener.class},(p,m,a)->null);
    try(var engine=new ReplayEngine(listener)) {
      set(runtime,"client",client); set(runtime,"engine",engine);
      int d=ReplayFixture.DEATH;
      long fatal=KillCamRuntime.now()-5200;
      for(int t=0;t<=d+4000;t+=100) {
        var s=frame(t,t==d,t<d?42:t<d+500?0:50);
        long at=fatal-d+t;
        if(s.death) loss.signal(HERO,300,DeathConfirmation.Signal.DEATH,at);
        assertTrue(engine.observe(at,s)); accepted(runtime,loss,at,s);
        if(confirmedFirst && t==d+100) {
          loss.signal(HERO,300,DeathConfirmation.Signal.ANNOUNCEMENT,at);
          assertTrue(engine.confirm(at,loss.ready(at))); loss.confirmed();
        }
      }
      // A few recovered frames arrive after the initial post-roll. In 1.2.0 the first
      // clip is pending, the rolling history is reset, and the next marker loses the fight.
      for(int offset=4100;offset<=5000;offset+=100) {
        var s=frame(d+offset,false,50); assertTrue(engine.observe(fatal+offset,s)); accepted(runtime,loss,fatal+offset,s);
      }
      if(actor) runtime.onActorDeath(new ActorDeath(player));
      else chat(runtime,ChatMessageType.GAMEMESSAGE,"Oh dear, you are dead!");
      long second=KillCamRuntime.now();
      boolean remapped=loss.needsMarker(second);
      if(secondFatal) {
        assertTrue("actual zero following observed recovery permits a genuinely separate death",remapped);
        return;
      }
      if(remapped) { // mimic the real capture sample that our deliberately absent model prevented
        var s=frame(d,true,50); assertTrue(engine.observe(second,s)); accepted(runtime,loss,second,s);
      }
      chat(runtime,ChatMessageType.BROADCAST,DeathBroadcastTest.RAW_LOSS);
      chat(runtime,ChatMessageType.BROADCAST,DeathBroadcastTest.RAW_LOSS);
      engine.pulse(second+ReplayClip.AFTER+100);
      long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
      while(engine.visibleDeaths().isEmpty() && System.nanoTime()<deadline) Thread.sleep(10);
      assertEquals("only one death should be released",1,engine.visibleDeaths().size());
      var clip=ReplayCodec.decode(engine.visibleDeaths().get(0).data);
      System.out.println("remapped="+remapped+" availableFrom="+clip.availableFrom+" eventTime="+clip.eventTime()+" deaths="+engine.visibleDeaths().size());
      assertEquals("original fight must be preserved",0,clip.availableFrom);
      assertEquals(10000,clip.eventTime());
      assertTrue("original pre-death projectile",clip.frames.stream().anyMatch(f->f.time<10000 && f.state.shot!=null));
      assertFalse("duplicate must not create second marker",remapped);
    }
  }
}
