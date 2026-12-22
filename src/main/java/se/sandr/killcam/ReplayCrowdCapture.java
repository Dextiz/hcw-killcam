package se.sandr.killcam;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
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
import se.sandr.killcam.ReplayCrowd.Observation;
import se.sandr.killcam.ReplayCrowd.Shot;
import se.sandr.killcam.ReplayPrecision.Spot;

/** Samples only actors near the local player, using short-lived identities within the current scene. */
final class ReplayCrowdCapture {
  private static final int RANGE = 12;
  private static final int PROJECTILE_RANGE = 24;
  private final IdentityHashMap<Actor, Integer> keys = new IdentityHashMap<>();
  private final IdentityHashMap<Player, CacheRequest.Look> looks = new IdentityHashMap<>();
  private final IdentityHashMap<Player, String> labels = new IdentityHashMap<>();
  private final IdentityHashMap<Player, Long> lastCombat = new IdentityHashMap<>();
  private final List<Actor> actors = new ArrayList<>(ReplayCrowd.ACTOR_LIMIT);
  private final int[] priorities = new int[ReplayCrowd.ACTOR_LIMIT];
  private final Deque<Integer> shotCycles = new ArrayDeque<>();
  private WorldView view;
  private WorldPoint center;
  private NPC pinned;
  private Player projectileFighter;
  private int nextKey;
  private long nextSample, nextRoster;
  private Observation[] snapshot = new Observation[0];

  void reset() {
    keys.clear();
    looks.clear();
    labels.clear();
    lastCombat.clear();
    actors.clear();
    shotCycles.clear();
    center = null;
    view = null;
    pinned = null;
    projectileFighter = null;
    nextSample = nextRoster = 0;
    snapshot = new Observation[0];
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

  Observation[] sample(Player local, NPC primary, long now) {
    return sample(local, primary, now, Integer.MAX_VALUE);
  }

  Observation[] sample(Player local, NPC primary, long now, int cycle) {
    return sample(local, primary, now, cycle, null);
  }

  static boolean relevantHit(Player local, Player target, boolean mine) {
    return local != null && target != null && target != local && target.getWorldView() == local.getWorldView()
        && (mine || local.getInteracting() == target || target.getInteracting() == local)
        && near(target, local.getWorldLocation(), RANGE);
  }

  boolean recentlyFought(Player target, long now) {
    Long last = lastCombat.get(target);
    return last != null && now >= last && now - last <= ReplayClip.BEFORE && target.getWorldView() == view;
  }

  // A combatant may leave the visible roster before ActorDeath arrives.
  // Retain identity only within this scene, bounded to two full player rosters.
  private void markCombat(Player target, long now) {
    if (lastCombat.size() >= 2 * ReplayCrowd.PLAYER_LIMIT && !lastCombat.containsKey(target)) {
      lastCombat.values().remove(Collections.min(lastCombat.values()));
    }
    lastCombat.put(target, now);
  }

  int playerTarget(Player player, Observation[] observed) {
    int id = key(player);
    if (id >= 0) for (var member : observed)
      if (member.key == id && member.look != null) return id;
    return -1;
  }

  Observation[] sample(Player local, NPC primary, long now, int cycle, Player hitByLocal) {
    WorldPoint position = local.getWorldLocation();
    ensureScene(local, position);
    // Melee and instant attacks need no projectile. A personal hitsplat is combat evidence
    // even when the attack animation or interaction has ended before the impact.
    if (hitByLocal != null) {
      projectileFighter = hitByLocal;
      if (!keys.containsKey(hitByLocal)) nextRoster = nextSample = 0;
    }
    if (primary != pinned) {
      pinned = primary;
      nextRoster = nextSample = 0;
    }
    if (now >= nextRoster) {
      view = local.getWorldView();
      center = position;
      updateRoster(local, primary, now);
      nextRoster = now + 1200;
    }
    if (now < nextSample && (projectileFighter == null || markFighter(now))) return snapshot;
    nextSample = now + ReplayCrowd.SAMPLE_MS;
    List<Observation> observed = new ArrayList<>(actors.size());
    for (Actor actor : actors) {
      if (!near(actor, position, RANGE) || actor.getWorldView() != view) continue;
      CacheRequest.Look look = null;
      String combatant = null;
      String label = null;
      int combatLevel = 0;
      int npc = -1;
      if (actor instanceof NPC) {
        npc = KillCamRuntime.observedNpcModel((NPC) actor);
        if (npc < 0) continue;
      } else {
        Player player = (Player) actor;
        var composition = player.getPlayerComposition();
        if (composition == null) continue;
        label = labels.computeIfAbsent(player, p -> ReplayNames.player(p.getName()));
        combatLevel = player.getCombatLevel();
        look = looks.get(player);
        if (look == null || !look.matches(composition)) {
          look = CacheRequest.Look.from(composition);
          looks.put(player, look);
        }
        boolean targeting = player.getInteracting() == local && player.getAnimation() >= 0
            || local.getInteracting() == player && local.getAnimation() >= 0;
        if (player == projectileFighter || targeting && (player.getHealthRatio() >= 0 || local.getHealthRatio() >= 0))
          combatant = label;
        if (combatant != null) markCombat(player, now);
      }
      var data = KillCamRuntime.ActorData.from(actor, actor instanceof Player);
      if (actor instanceof Player) {
        data.spots = effects(actor, cycle);
        Player player = (Player) actor;
        if (combatant != null || player == local.getInteracting() || player.getInteracting() == local
            || recentlyFought(player, now)) data.playerBar = visibleBar(player);
      }
      observed.add(new Observation(keys.get(actor), npc, look, data,
          combatant, now, label, combatLevel));
    }
    projectileFighter = null;
    snapshot = observed.toArray(new Observation[0]);
    return snapshot;
  }

  static int visibleBar(Player player) {
    int ratio = player.getHealthRatio();
    if (ratio < 0) return -1;
    int scale = player.getHealthScale();
    if (scale <= 0 || ratio > scale) return -1;
    return Math.max(ratio > 0 ? 1 : 0, (int) (ratio * (long) ReplayPrecision.BAR_WIDTH / scale));
  }

  // Keep the exact time of a shot for PK attribution, without sampling 100 poses again.
  // Earlier observations are shared by the recorder and must stay immutable.
  private boolean markFighter(long now) {
    int fighter = key(projectileFighter);
    for (int i = 0; i < snapshot.length; i++) {
      var old = snapshot[i];
      if (old.key != fighter || old.look == null) continue;
      int fill = visibleBar(projectileFighter);
      var pose = fill == old.actor.playerBar ? old.actor : old.actor.withBar(fill, 0, -1);
      markCombat(projectileFighter, now);
      if (old.observedAt != now || old.combatant == null || pose != old.actor) {
        snapshot = snapshot.clone();
        snapshot[i] = new Observation(fighter, old.npc, old.look, pose,
            old.localLabel, now, old.localLabel, old.combatLevel);
      }
      projectileFighter = null;
      return true;
    }
    return false;
  }

  private static Spot[] effects(Actor actor, int cycle) {
    var effects = actor.getSpotAnims();
    if (effects == null) return null;
    List<Spot> active = null;
    for (net.runelite.api.ActorSpotAnim spot : effects) {
      if (spot.getStartCycle() > cycle || spot.getId() < 0 || spot.getId() > 65535 || spot.getFrame() < 0 || spot.getFrame() > 65535
          || spot.getHeight() < -4096 || spot.getHeight() > 4096) continue;
      if (active == null) active = new ArrayList<>(ReplayPrecision.MAX_SPOTS);
      active.add(new Spot(spot.getId(), spot.getFrame(), spot.getHeight()));
      if (active.size() == ReplayPrecision.MAX_SPOTS) break;
    }
    return active == null ? null : active.toArray(new Spot[0]);
  }

  private void updateRoster(Player local, NPC primary, long now) {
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
        select(player, player == projectileFighter ? -1 : involved ? distance : RANGE + 1 + distance,
            start, ReplayCrowd.PLAYER_LIMIT);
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
    lastCombat.values().removeIf(time -> now < time || now - time > ReplayClip.BEFORE);
    labels.keySet().removeIf(player -> !keys.containsKey(player));
  }

  private int distanceToCenter(Actor actor) {
    return actor.getLocalLocation() == null ? Integer.MAX_VALUE : actor.getWorldLocation().distanceTo(center);
  }

  // Keep the nearest actors of each type, preferring participants. Ties follow world-view order.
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

  // Allocate a single set of keys even when a projectile arrives before the first roster sample.
  private void ensureScene(Player local, WorldPoint position) {
    if (center != null && view == local.getWorldView() && center.distanceTo(position) <= RANGE) return;
    reset();
    center = position;
    view = local.getWorldView();
  }

  // A tile alone cannot identify a shooter in multi. Require the exact opponent as well,
  // and prefer dropping an ambiguous shot to assigning another player's attack to us.
  Actor shooter(Projectile projectile, Player local) {
    Actor source = projectile.getSourceActor();
    if (source != null) return source;
    Actor target = projectile.getTargetActor();
    if (target == null || target == local || target != local.getInteracting()
        || target.getWorldView() != local.getWorldView()) return null;
    WorldPoint origin = projectile.getSourcePoint();
    if (origin == null || !origin.equals(local.getWorldLocation())
        && !origin.equals(KillCamRuntime.renderedTile(local))) return null;
    for (Actor actor : actors) {
      if (actor == target || actor.getInteracting() != target) continue;
      if (origin.equals(actor.getWorldLocation()) || origin.equals(KillCamRuntime.renderedTile(actor))) return null;
    }
    return local;
  }

  Shot shot(Projectile projectile, Player local, int cycle) {
    return shot(projectile, local, cycle, shooter(projectile, local));
  }

  Shot shot(Projectile projectile, Player local, int cycle, Actor source) {
    Actor target = projectile.getTargetActor();
    boolean bossEffect = zulrahEffect(projectile.getId()) && (target == null || target == local);
    boolean involved = source == local || target == local || keys.containsKey(source) || keys.containsKey(target);
    if (!involved && !(bossEffect && (source == null || zulrah(source)))) return null;
    WorldPoint position = local.getWorldLocation();
    WorldPoint from = projectile.getSourcePoint(), to = projectile.getTargetPoint();
    if (from == null && source != null) from = source.getWorldLocation();
    if (to == null && target != null) to = target.getWorldLocation();
    if (from == null || to == null || from.distanceTo(position) > PROJECTILE_RANGE
        || to.distanceTo(position) > PROJECTILE_RANGE) return null;
    if (source == local && target instanceof Player) from = KillCamRuntime.renderedTile(local);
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
      ensureScene(local, position);
      projectileFighter = (Player) other;
      if (!keys.containsKey(other)) nextRoster = nextSample = 0;
    }
    String combatant = other instanceof Player ? ((Player) other).getName() : null;
    int tracking = Shot.TILE;
    if (target == local) tracking = Shot.LOCAL;
    else if (target != null) {
      // The first shot may arrive before the next roster sample. Use the same scene-local slot.
      if (target == projectileFighter && !keys.containsKey(target)) keys.put(target, nextKey++ & 65535);
      tracking = key(target);
    }
    return new Shot(0, effect, delay, duration, from.getX(), from.getY(), to.getX(), to.getY(),
        combatant, npcShot).tracking(tracking);
  }
}
