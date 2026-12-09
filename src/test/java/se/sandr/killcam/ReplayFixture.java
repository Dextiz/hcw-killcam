package se.sandr.killcam;

/** An isolated synthetic death with gear, projectiles and camera movement. */
final class ReplayFixture {
  static final int DEATH = 7600;

  static ReplayClip clip(int revision) {
    ReplayRecorder recorder = new ReplayRecorder();
    for (int time = 0; time <= DEATH + ReplayClip.AFTER; time += 100)
      recorder.sample(time, sample(time, revision));
    if (recorder.finish(DEATH + ReplayClip.AFTER) != null)
      throw new IllegalStateException("Recorder released an unconfirmed death");
    recorder.confirm(DEATH + ReplayClip.AFTER + 500, DEATH);
    ReplayClip clip = recorder.finish(DEATH + ReplayClip.AFTER + 500);
    if (clip == null) throw new IllegalStateException("Expected confirmed death");
    return clip;
  }

  static KillCamRuntime.Sample sample(int time, int revision) {
    KillCamRuntime.Sample sample = new KillCamRuntime.Sample();
    sample.world = 300;
    sample.revision = revision;
    sample.name = "HCW Demo";
    sample.hcw = true;
    sample.death = time == DEATH;
    CacheRequest.Look look = new CacheRequest.Look();
    look.morph = -1;
    look.slots = new int[] {1163, 1007, 1704, time < 3200 ? 1303 : 4587, 1127, 1201, -1, 1079, -1, 7462, 3105, -1};
    for (int i = 0; i < look.slots.length; i++) look.slots[i] = look.slots[i] < 0 ? 0 : look.slots[i] + 2048;
    look.colors = new int[5];
    look.dyes = new short[12][];
    look.textures = new short[12][];
    sample.look = look;
    KillCamRuntime.State state = new KillCamRuntime.State();
    boolean dead = time >= DEATH;
    state.actor = actor(3221 + Math.min(time / 1700, 2), 3218, 1210,
        dead ? 836 : time >= 3000 ? 390 : 819, dead ? Math.min((time - DEATH) / 180, 8) : time / 140 % 5);
    state.npc = new KillCamRuntime.NpcData();
    state.npc.id = 260;
    state.npc.actor = actor(3225, 3220, 256, time > 4000 ? 81 : 90, time / 160 % 5);
    state.npc.hp = 4;
    state.npc.scale = 5;
    state.hp = dead ? 0 : time > 3500 ? 18 : 42;
    state.max_hp = 50;
    state.camera = new int[] {250 + Math.min(Math.max(0, time - 2000), 2800) / 6, 252, 2050};
    if (time == 1500) state.hit = new int[] {1, 4};
    else if (time == 4200 || time == DEATH) state.hit = new int[] {0, 18};
    if (time == DEATH - 600) {
      state.shot = new KillCamRuntime.ShotData();
      state.shot.id = 54;
      state.shot.dx = 2;
      state.shot.dy = 2;
      state.shot.duration = 600;
    }
    sample.state = state;
    sample.overheads = new KillCamRuntime.OverheadData();
    sample.overheads.player = new int[0][];
    sample.overheads.npc = new int[0][];
    return sample;
  }

  private static KillCamRuntime.ActorData actor(int x, int y, int yaw, int seq, int frame) {
    KillCamRuntime.ActorData actor = new KillCamRuntime.ActorData();
    actor.x = x;
    actor.y = y;
    actor.yaw = yaw;
    actor.seq = seq;
    actor.frame = frame;
    return actor;
  }
}
