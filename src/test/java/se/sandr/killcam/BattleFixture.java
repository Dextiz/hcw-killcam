package se.sandr.killcam;

import java.nio.file.Files;
import java.nio.file.Path;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.MotionData;

/** Deterministic stress fixture. Only the dev jar receives the non-shareable recording. */
public final class BattleFixture {
  static final int PLAYERS = 50, NPCS = 50, SHOTS = 140;
  private static final int X = 3238, Y = 3701;
  private static final int[] WEAPONS = {1387, 861, 1383, 861, 1387};
  private static final int[] SPELLS = {156, 17, 362, 16, 130};

  private static String label(int i) { return (i < 25 ? "Ember " : "Frost ") + (1 + i % 25); }

  private static ActorData pose(double x, double y, int seq, int frame, boolean attacking) {
    var a = new ActorData();
    int u = (int)Math.round((X + x + .5) * 128), v = (int)Math.round((Y + y + .5) * 128);
    a.x = u >> 7;
    a.y = v >> 7;
    a.yaw = (int)Math.round(Math.atan2(x, y) * 1024 / Math.PI) & 2047;
    a.seq = seq;
    a.frame = frame;
    a.motion = new MotionData(u & 127, v & 127, -1, 0, attacking);
    return a;
  }

  private static ActorData fighter(int i, int t) {
    int col = i % 25 / 5, row = i % 5;
    int side = i < 25 ? -1 : 1;
    double closing = Math.max(0, 1 - t / 4350.0);
    double x = side * (1.7 + col * 1.15 + closing * 2.5) + .43 * Math.cos(t * .0014 + i);
    double y = (row - 2) * 1.58 + .56 * Math.sin(t * .0017 + i * 1.3) + .22 * (col % 2);
    int age = Math.floorMod(t - i * 100, 5000);
    boolean attack = age < 700;
    int seq = WEAPONS[row] == 861 ? 426 : 711;
    var a = pose(x, y, attack ? seq : 819, attack ? age / 100 : (t / 100 + i) % 8, attack);
    if (age >= 1400 && age < 1800)
      a.spots = new ReplayPrecision.Spot[]{new ReplayPrecision.Spot(369, (age - 1400) / 100, 0)};
    return a;
  }

  private static ActorData skeleton(int i, int t) {
    double angle = 2 * Math.PI * i / NPCS + t * .00012;
    double radius = 8.6 + .6 * Math.cos(i * 3.25 + t * .0019) - 1.7 * Math.min(1, t / 6000.0);
    boolean attack = (i + t / 100) % 23 < 5;
    return pose(radius * Math.cos(angle), radius * Math.sin(angle), attack ? 260 : 259,
        (i + t / 100) % 5, attack);
  }

  static ReplayClip record(int shots) {
    return record(shots, ReplayCrowd.SAMPLE_MS);
  }

  static ReplayClip record(int shots, int interval) {
    if (interval != 20 && interval != ReplayCrowd.SAMPLE_MS) throw new IllegalArgumentException();
    int marker = ReplayFixture.DEATH;
    ReplayRecorder recorder = new ReplayRecorder();
    CacheRequest.Look[] gear = new CacheRequest.Look[PLAYERS];
    for (int i = 0; i < PLAYERS; i++) {
      var look = ReplayFixture.sample(0,243).look;
      look.slots[1] = 2048 + (i < 25 ? 1007 : 1021);
      look.slots[3] = 2048 + WEAPONS[i % 5];
      if (WEAPONS[i % 5] == 861) look.slots[5] = 0;
      look.slots[4] = 2048 + (i < 25 ? 1127 : 1123);
      gear[i] = look;
    }
    var items = ReplayItemsTest.recorded().items;
    int shot = 0;
    for (int now = 0; now <= marker + ReplayClip.AFTER; now += interval) {
      int t = now - (marker - ReplayClip.BEFORE);
      var s = ReplayFixture.sample(now,243);
      s.name = "Battle Test";
      s.rich = true;
      s.levels = Replay12Test.stats(s.state.hp,99,1920);
      if (s.death) s.items = items;
      s.state.camera = ReplayClip.standardCamera();
      s.state.shot = null;
      s.state.actor.x = X;
      s.state.actor.y = Y;
      s.state.hit = t == 2400 ? new int[]{0,24} : t == ReplayClip.BEFORE ? new int[]{0,18} : null;
      if (t > ReplayClip.BEFORE + 1700) s.state.visible = false;
      s.state.npc = null;
      s.crowd = new ReplayCrowd.Observation[PLAYERS + NPCS];
      for (int i = 0; i < PLAYERS; i++)
        s.crowd[i] = new ReplayCrowd.Observation(i,-1,gear[i],fighter(i,t),label(i),now,label(i),77+i);
      for (int i = 0; i < NPCS; i++)
        s.crowd[PLAYERS+i] = new ReplayCrowd.Observation(PLAYERS+i,70,null,skeleton(i,t));
      if (t >= 0 && t < ReplayClip.LENGTH) {
        while (shot < shots && shot * ReplayClip.LENGTH / shots < t + interval) {
          int from = (t / 100 + shot % Math.max(1, shots / SHOTS)) % PLAYERS;
          int to = (from + 25) % PLAYERS;
          var a = s.crowd[from].actor;
          var b = s.crowd[to].actor;
          boolean incoming = (t == 1800 || t == ReplayClip.BEFORE - 600) && shot == t * shots / ReplayClip.LENGTH;
          s.crowdShot = new ReplayCrowd.Shot(0,SPELLS[from % 5],0,600,a.x,a.y,
              incoming ? X : b.x,incoming ? Y : b.y,label(incoming ? from : to),false)
              .tracking(incoming ? ReplayCrowd.Shot.LOCAL : to);
          // Several projectiles can be observed on the same client tick.
          if ((shot+1)*ReplayClip.LENGTH/shots < t+interval) {
            var extra = ReplayFixture.sample(now,243);
            extra.name = s.name;
            extra.state = s.state;
            extra.rich = true;
            extra.death = false;
            extra.crowd = s.crowd;
            extra.crowdShot = s.crowdShot;
            recorder.sample(now,extra);
          }
          shot++;
        }
      }
      recorder.sample(now,s);
      if (s.death) {
        recorder.nameKiller(now,s.name,label(14));
        recorder.confirm(now,now);
      }
    }
    ReplayClip c = recorder.finish(marker+ReplayClip.AFTER);
    if (c == null) throw new AssertionError("Missing battle death");
    return c;
  }

  public static void main(String[] args) throws Exception {
    ReplayClip clip = record(SHOTS);
    clip.test = true;
    byte[] data = ReplayCodec.encodePrivate(clip);
    if (!ReplayCodec.decode(data).test) throw new AssertionError("Expected dev-only recording");
    Path path = Path.of(args[0]);
    Files.createDirectories(path.getParent());
    Files.write(path, data);
  }

  private BattleFixture() {}
}
