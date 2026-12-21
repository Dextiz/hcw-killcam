package se.sandr.killcam;

/** An isolated synthetic death with gear, projectiles and camera movement. */
final class ReplayFixture {
  static final int DEATH = ReplayClip.BEFORE + 600;

  // One renderable face stands in for the client cache in playback tests.
  static void loadPlayer(ReplayEngine.Assets assets) {
    net.runelite.api.Model model = (net.runelite.api.Model) java.lang.reflect.Proxy.newProxyInstance(
        net.runelite.api.Model.class.getClassLoader(), new Class<?>[]{net.runelite.api.Model.class},
        (proxy, method, args) -> {
          switch (method.getName()) {
            case "getVerticesCount": return 3;
            case "getFaceCount": return 1;
            case "getVerticesX": return new float[]{0, 60, 0};
            case "getVerticesY": return new float[]{0, 0, -60};
            case "getVerticesZ": return new float[3];
            case "getFaceIndices1": return new int[]{0};
            case "getFaceIndices2": return new int[]{1};
            case "getFaceIndices3": return new int[]{2};
            case "getFaceColors1":
            case "getFaceColors2":
            case "getFaceColors3": return new int[]{100};
            default: return null;
          }
        });
    if (!assets.model(0, model)) throw new AssertionError("Could not load test model");
  }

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

  static ReplayClip multiPvpClip(int revision) {
    ReplayClip clip = clip(revision);
    clip.killer = "fighter 0";
    int[] weapons = {4151, 4587, 1333, 1215, 1305, 1319, 4675, 861, 1399, 5698};
    int firstOutfit = clip.looks.size();
    int firstActor = 25;
    for (int i = 0; i < weapons.length; i++) {
      CacheRequest.Look gear = sample(0, revision).look;
      gear.slots[3] = 2048 + weapons[i];
      clip.looks.add(gear);
      clip.combatants.put(firstActor + i, "fighter " + i);
      clip.crowd.shots.add(new ReplayCrowd.Shot(3000 + 300 * i, 50 + i, 0, 600, 3225 + i, 3220,
          3223, 3218, "Fighter " + i));
    }
    clip.combatants.put(100, "early fighter");
    clip.crowd.frames.add(new ReplayCrowd.Frame(0, new ReplayCrowd.Member[] {
        new ReplayCrowd.Member(100, ~firstOutfit, actor(3224, 3217, 1210, 390, 0)),
        new ReplayCrowd.Member(101, ~firstOutfit, actor(3220, 3216, 1210, 819, 0)),
        new ReplayCrowd.Member(102, 260, actor(3225, 3220, 256, 90, 0))
    }));
    for (int time = 100; time <= 9600; time += ReplayCrowd.SAMPLE_MS) {
      ReplayCrowd.Member[] current = new ReplayCrowd.Member[weapons.length];
      for (int i = 0; i < current.length; i++) {
        int x = 3221 + i % 4 + (time / (600 + 100 * i)) % 3;
        int y = 3216 + i / 3 + (time / (900 + 100 * i)) % 2;
        int sequence = (time / 600 + i) % 4 == 0 ? 390 : 819;
        current[i] = new ReplayCrowd.Member(firstActor + i, ~(firstOutfit + i),
            actor(x, y, (1210 + 43 * i) % 2048, sequence, (time / 100 + i) % 5));
      }
      clip.crowd.frames.add(new ReplayCrowd.Frame(time, current));
    }
    clip.crowd.frames.add(new ReplayCrowd.Frame(9700, new ReplayCrowd.Member[0]));
    clip.crowd.shots.add(new ReplayCrowd.Shot(6000, 88, 0, 600, 3224, 3217, 3223, 3218, "Early fighter"));
    clip.crowd.shots.add(new ReplayCrowd.Shot(6200, 89, 0, 600, 3220, 3216, 3223, 3218, null));
    return clip;
  }

  static ReplayClip densePvpClip(int revision) {
    ReplayClip clip = multiPvpClip(revision);
    ReplayCrowd.Member[] roster = clip.crowd.frames.get(1).members;
    clip.crowd.frames.clear();
    var random = new java.util.Random(20);
    for (int time = 0; time <= ReplayClip.LENGTH; time += ReplayCrowd.SAMPLE_MS) {
      ReplayCrowd.Member[] moving = new ReplayCrowd.Member[roster.length];
      for (int i = 0; i < roster.length; i++) {
        ReplayCrowd.Member member = roster[i];
        var state = actor(3200 + random.nextInt(160), 3200 + random.nextInt(160), random.nextInt(2048),
            random.nextInt(32768), random.nextInt(65536));
        moving[i] = new ReplayCrowd.Member(member.key, member.model, state);
      }
      clip.crowd.frames.add(new ReplayCrowd.Frame(time, moving));
    }
    return clip;
  }

  static KillCamRuntime.Sample pkSample(int time, int revision) {
    return pkSample(time, revision, time);
  }

  static KillCamRuntime.Sample pkSample(int time, int revision, long observedAt) {
    KillCamRuntime.Sample sample = sample(time, revision);
    sample.death = false;
    sample.state.hp = 42;
    sample.bank = new LocalBankValue.Report(500, false);
    if (time <= DEATH) {
      CacheRequest.Look opponent = sample(0, revision).look;
      opponent.slots[3] = 2048 + 4151;
      sample.crowd = new ReplayCrowd.Observation[] {
          new ReplayCrowd.Observation(25, -1, opponent, sample.state.npc.actor, "Mega Hard", observedAt)
      };
    }
    return sample;
  }

  static ReplayClip pkClip(int revision) {
    ReplayRecorder recorder = new ReplayRecorder();
    for (int time = 0; time < DEATH; time += 100) recorder.sample(time, pkSample(time, revision));
    ReplayRecorder pk = recorder.forkForPk(DEATH, pkSample(DEATH, revision), "Mega Hard");
    if (pk == null) throw new IllegalStateException("Expected engaged PK victim");
    for (int time = DEATH + 100; time <= DEATH + ReplayClip.AFTER; time += 100)
      pk.sample(time, pkSample(time, revision));
    ReplayClip clip = pk.finish(DEATH + ReplayClip.AFTER);
    if (clip == null) throw new IllegalStateException("Expected a complete PK replay");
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
