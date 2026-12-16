package se.sandr.killcam;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import net.runelite.api.Actor;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.Projectile;
import net.runelite.api.WorldView;
import net.runelite.api.coords.WorldArea;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.SpotanimID;

/** Samples only actors near the local player, using short-lived identities within the current scene. */
final class ReplayCrowdCapture {
  private static final int RANGE = 12;
  private static final int PROJECTILE_RANGE = 24;
  private final IdentityHashMap<Actor, Integer> keys = new IdentityHashMap<>();
  private final IdentityHashMap<Player, CacheRequest.Look> looks = new IdentityHashMap<>();
  private final List<Actor> actors = new ArrayList<>(ReplayCrowd.ACTOR_LIMIT);
  private final int[] priorities = new int[ReplayCrowd.ACTOR_LIMIT];
  private final Deque<Integer> shotCycles = new ArrayDeque<>();
  private WorldView view;
  private WorldPoint center;
  private NPC pinned;
  private Player projectileFighter;
  private int nextKey;
  private long nextSample, nextRoster;
  private ReplayCrowd.Observation[] snapshot = new ReplayCrowd.Observation[0];

  void reset() {
    keys.clear();
    looks.clear();
    actors.clear();
    shotCycles.clear();
    center = null;
    view = null;
    pinned = null;
    projectileFighter = null;
    nextSample = nextRoster = 0;
    snapshot = new ReplayCrowd.Observation[0];
  }

  boolean needsSample(long now) { return !actors.isEmpty() && now >= nextSample; }

  void rosterChanged() { nextRoster = 0; }

  void sampleChanged() { nextSample = 0; }

  int key(Actor actor) { return keys.getOrDefault(actor, -1); }

  boolean acceptShot(int cycle) {
    while (!shotCycles.isEmpty() && cycle - shotCycles.peekFirst() > ReplayClip.LENGTH / 20) shotCycles.removeFirst();
    if (shotCycles.size() >= ReplayCrowd.MAX_SHOTS) return false;
    shotCycles.addLast(cycle);
    return true;
  }

  ReplayCrowd.Observation[] sample(Player local, NPC primary, long now) {
    WorldPoint position = local.getWorldLocation();
    if (view != local.getWorldView() || center == null || center.distanceTo(position) > RANGE) reset();
    if (primary != pinned) {
      pinned = primary;
      nextRoster = nextSample = 0;
    }
    if (now >= nextRoster) {
      view = local.getWorldView();
      center = position;
      updateRoster(local, primary);
      nextRoster = now + 1200;
    }
    if (now < nextSample) return snapshot;
    nextSample = now + ReplayCrowd.SAMPLE_MS;
    List<ReplayCrowd.Observation> observed = new ArrayList<>(actors.size());
    for (Actor actor : actors) {
      if (!near(actor, position, RANGE) || actor.getWorldView() != view) continue;
      CacheRequest.Look look = null;
      String combatant = null;
      int npc = -1;
      if (actor instanceof NPC) {
        npc = KillCamRuntime.observedNpcModel((NPC) actor);
        if (npc < 0) continue;
      } else {
        Player player = (Player) actor;
        if (player.getPlayerComposition() == null) continue;
        look = CacheRequest.Look.from(player.getPlayerComposition());
        CacheRequest.Look previous = looks.get(player);
        if (previous != null && previous.sameAs(look)) look = previous;
        else looks.put(player, look);
        boolean targeting = player.getInteracting() == local && player.getAnimation() >= 0
            || local.getInteracting() == player && local.getAnimation() >= 0;
        if (player == projectileFighter || targeting && (player.getHealthRatio() >= 0 || local.getHealthRatio() >= 0))
          combatant = player.getName();
      }
      observed.add(new ReplayCrowd.Observation(keys.get(actor), npc, look, KillCamRuntime.ActorData.from(actor), combatant, now));
    }
    projectileFighter = null;
    snapshot = observed.toArray(new ReplayCrowd.Observation[0]);
    return snapshot;
  }

  private void updateRoster(Player local, NPC primary) {
    actors.clear();
    if (view != null) {
      for (NPC npc : view.npcs()) {
        int distance = distanceToCenter(npc);
        if (distance <= RANGE) select(npc, npc == primary ? -1 : distance, 0, ReplayCrowd.NPC_LIMIT);
      }
      int start = actors.size();
      Actor target = local.getInteracting();
      for (Player player : view.players()) {
        if (player == local || player.getPlayerComposition() == null) continue;
        int distance = distanceToCenter(player);
        if (distance > RANGE) continue;
        boolean involved = player == projectileFighter || player == target || player.getInteracting() == local;
        select(player, involved ? distance : RANGE + 1 + distance, start, ReplayCrowd.PLAYER_LIMIT);
      }
    }
    IdentityHashMap<Actor, Integer> active = new IdentityHashMap<>();
    for (Actor actor : actors) {
      Integer key = keys.get(actor);
      if (key == null) key = nextKey++ & 65535;
      active.put(actor, key);
    }
    keys.clear();
    keys.putAll(active);
    looks.keySet().removeIf(player -> !keys.containsKey(player));
  }

  private int distanceToCenter(Actor actor) {
    return actor.getLocalLocation() == null ? Integer.MAX_VALUE : actor.getWorldLocation().distanceTo(center);
  }

  // Keep only the best ten of each type. Equal priorities retain the world view's iteration order.
  private void select(Actor actor, int priority, int start, int limit) {
    int end = actors.size();
    if (end == start + limit) {
      if (priority >= priorities[end - 1]) return;
      end--;
      actors.remove(end);
    }
    int index = end;
    while (index > start && priority < priorities[index - 1]) {
      priorities[index] = priorities[index - 1];
      index--;
    }
    priorities[index] = priority;
    actors.add(index, actor);
  }

  private static boolean near(Actor actor, WorldPoint position, int range) {
    return actor.getLocalLocation() != null && actor.getWorldLocation().distanceTo(position) <= range;
  }

  static boolean zulrah(Actor actor) {
    if (!(actor instanceof NPC)) return false;
    int id = ((NPC) actor).getId();
    return id == NpcID.SNAKEBOSS_BOSS_RANGED || id == NpcID.SNAKEBOSS_BOSS_MAGIC
        || id == NpcID.SNAKEBOSS_BOSS_MELEE;
  }

  static boolean zulrahEffect(int effect) {
    return effect == SpotanimID.SNAKEBOSS_ORB || effect == SpotanimID.SNAKEBOSS_DOUBLE_ORB
        || effect == SpotanimID.SNAKEBOSS_FIREBALL || effect == SpotanimID.SNAKEBOSS_EGG;
  }

  // Neither actor reference is guaranteed. Never infer a projectile from a hitsplat,
  // or classify a player's attack as an NPC shot just because they share a tile.
  private static boolean matchesOrigin(Actor npc, Player local, WorldPoint from) {
    if (!zulrah(npc) || npc.getWorldView() != local.getWorldView()) return false;
    WorldArea area = npc.getWorldArea();
    return area != null && area.contains(from);
  }

  private boolean zulrahAt(Player local, WorldPoint from) {
    if (matchesOrigin(pinned, local, from) || matchesOrigin(local.getInteracting(), local, from)) return true;
    for (Actor actor : actors) if (matchesOrigin(actor, local, from)) return true;
    return false;
  }

  ReplayCrowd.Shot shot(Projectile projectile, Player local, int cycle) {
    Actor source = projectile.getSourceActor(), target = projectile.getTargetActor();
    boolean bossEffect = zulrahEffect(projectile.getId()) && (target == null || target == local);
    boolean involved = source == local || target == local || keys.containsKey(source) || keys.containsKey(target);
    if (!involved && !(bossEffect && (source == null || zulrah(source)))) return null;
    WorldPoint position = local.getWorldLocation();
    WorldPoint from = projectile.getSourcePoint(), to = projectile.getTargetPoint();
    if (from == null && source != null) from = source.getWorldLocation();
    if (to == null && target != null) to = target.getWorldLocation();
    if (from == null || to == null || from.distanceTo(position) > PROJECTILE_RANGE
        || to.distanceTo(position) > PROJECTILE_RANGE) return null;
    int delay = (projectile.getStartCycle() - cycle) * 20;
    int duration = (projectile.getEndCycle() - projectile.getStartCycle()) * 20;
    int effect = projectile.getId();
    if (duration <= 0 || duration > 5000 || Math.abs(delay) > 5000 || effect < 0 || effect > 65535) return null;
    boolean npcShot = source instanceof NPC && keys.containsKey(source) && !(target instanceof Player && target != local);
    if (bossEffect && !npcShot)
      npcShot = source == null ? zulrahAt(local, from) : matchesOrigin(source, local, from);
    if (!involved && !npcShot) return null;
    Actor other = source == local ? target : target == local ? source : null;
    if (other instanceof Player) {
      projectileFighter = (Player) other;
      nextRoster = nextSample = 0;
    }
    String combatant = other instanceof Player ? ((Player) other).getName() : null;
    return new ReplayCrowd.Shot(0, effect, delay, duration, from.getX(), from.getY(), to.getX(), to.getY(),
        combatant, npcShot);
  }
}
