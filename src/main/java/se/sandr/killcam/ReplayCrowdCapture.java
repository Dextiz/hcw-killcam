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
import se.sandr.killcam.ReplayCrowd.Observation;
import se.sandr.killcam.ReplayCrowd.Shot;
import se.sandr.killcam.ReplayPrecision.Spot;

final class ReplayCrowdCapture {
  private static final int RANGE = 12;
  private static final int PROJECTILE_RANGE = 24;
  private static final long NO_COMBAT = Long.MIN_VALUE;
  private final IdentityHashMap<Actor, ActorEntry> identities = new IdentityHashMap<>();
  private int generation, combatCount;

  private static final class ActorEntry {
    int key = -1, generation;
    long fought = NO_COMBAT;
    CacheRequest.Look look;
    String label;
    boolean idle() { return key < 0 && fought == NO_COMBAT; }
    void departed() { key = -1; look = null; label = null; }
  }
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
    identities.clear();
    combatCount = 0;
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

  int key(Actor actor) {
    ActorEntry entry = identities.get(actor);
    return entry == null ? -1 : entry.key;
  }

  private ActorEntry identify(Actor actor) {
    ActorEntry entry = identities.computeIfAbsent(actor, ignored -> new ActorEntry());
    if (entry.key < 0) entry.key = nextKey++ & 65535;
    return entry;
  }

  void recordDots(PovDots dots, int team, PovTrack.Buffer out, long t) {
    dots.read(identities, e -> e.key, team, out, t);
  }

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
    ActorEntry entry = identities.get(target);
    return entry != null && entry.fought != NO_COMBAT && now >= entry.fought
        && now - entry.fought <= ReplayClip.BEFORE && target.getWorldView() == view;
  }

  private void markCombat(Player target, long now) {
    ActorEntry entry = identities.get(target);
    if (entry.fought == NO_COMBAT) {
      if (combatCount >= 2 * ReplayCrowd.PLAYER_LIMIT) {
        ActorEntry oldest = null;
        for (ActorEntry candidate : identities.values())
          if (candidate.fought != NO_COMBAT && (oldest == null || candidate.fought < oldest.fought)) oldest = candidate;
        oldest.fought = NO_COMBAT;
        identities.values().removeIf(ActorEntry::idle);
      } else combatCount++;
    }
    entry.fought = now;
  }

  int playerTarget(Player player, Observation[] observed) {
    int id = key(player);
    if (id >= 0) for (var member : observed)
      if (member.key == id && member.look != null) return id;
    return -1;
  }

  Observation[] sample(Player local, NPC primary, long now, int cycle, Player hitByLocal) {
    return sample(local, primary, null, now, cycle, hitByLocal);
  }

  Observation[] sample(Player local, NPC primary, KillCamRuntime.NpcData primaryPose,
      long now, int cycle, Player hitByLocal) {
    WorldPoint position = local.getWorldLocation();
    ensureScene(local, position);
    if (hitByLocal != null) {
      projectileFighter = hitByLocal;
      if (key(hitByLocal) < 0) nextRoster = nextSample = 0;
    }
    if (primary != pinned) {
      pinned = primary;
      nextRoster = nextSample = 0;
    }
    if (now >= nextRoster) {
      view = local.getWorldView();
      center = position;
      updateRoster(local, primary, now);
      if (actors.isEmpty() && snapshot.length > 0) nextSample = 0;
      nextRoster = now + 1200;
    }
    if (now < nextSample && (projectileFighter == null || markFighter(now, cycle, hitByLocal, position))) return snapshot;
    nextSample = now + ReplayCrowd.SAMPLE_MS;
    List<Observation> observed = new ArrayList<>(actors.size());
    for (Actor actor : actors) {
      if (!near(actor, position, RANGE) || actor.getWorldView() != view) continue;
      ActorEntry entry = identities.get(actor);
      CacheRequest.Look look = null;
      String combatant = null;
      String label = null;
      int combatLevel = 0;
      int npc = -1;
      boolean shared = actor == primary && primaryPose != null;
      if (actor instanceof NPC) {
        npc = shared ? primaryPose.id : KillCamRuntime.resolvedNpcModel((NPC) actor);
        if (npc < 0) continue;
      } else {
        Player player = (Player) actor;
        var composition = player.getPlayerComposition();
        if (composition == null) continue;
        if (entry.label == null) entry.label = ReplayNames.player(player.getName());
        label = entry.label;
        combatLevel = player.getCombatLevel();
        look = entry.look = reuseLook(composition, entry.look);
        boolean targeting = player.getInteracting() == local && player.getAnimation() >= 0
            || local.getInteracting() == player && local.getAnimation() >= 0;
        if (player == projectileFighter || targeting && (player.getHealthRatio() >= 0 || local.getHealthRatio() >= 0))
          combatant = label;
        if (combatant != null) markCombat(player, now);
      }
      var data = shared ? primaryPose.actor.coarse() : KillCamRuntime.ActorData.from(actor, actor instanceof Player);
      if (actor instanceof Player) {
        data.spots = effects(actor, cycle);
        Player player = (Player) actor;
        if (combatant != null || player == local.getInteracting() || player.getInteracting() == local
            || recentlyFought(player, now)) data.playerBar = visibleBar(player);
      }
      observed.add(new Observation(entry.key, npc, look, data,
          combatant, now, label, combatLevel));
    }
    projectileFighter = null;
    snapshot = observed.toArray(new Observation[0]);
    return snapshot;
  }

  static CacheRequest.Look reuseLook(net.runelite.api.PlayerComposition composition, CacheRequest.Look previous) {
    return previous != null && previous.matches(composition) ? previous : CacheRequest.Look.from(composition);
  }

  static int visibleBar(Player player) {
    int ratio = player.getHealthRatio();
    if (ratio < 0) return -1;
    int scale = player.getHealthScale();
    if (scale <= 0 || ratio > scale) return -1;
    return Math.max(ratio > 0 ? 1 : 0, (int) (ratio * (long) ReplayPrecision.BAR_WIDTH / scale));
  }

  private boolean markFighter(long now, int cycle, Player hit, WorldPoint position) {
    ActorEntry entry = identities.get(projectileFighter);
    if (entry == null || entry.key < 0) return false;
    int fighter = entry.key;
    for (int i = 0; i < snapshot.length; i++) {
      var old = snapshot[i];
      if (old.key != fighter || old.look == null) continue;
      var look = old.look;
      var pose = old.actor;
      if (hit != null) {
        var composition = hit.getPlayerComposition();
        if (composition == null || hit.getWorldView() != view || !near(hit, position, RANGE)) return false;
        look = entry.look = reuseLook(composition, old.look);
        pose = KillCamRuntime.ActorData.from(hit, true);
        pose.spots = effects(hit, cycle);
        pose.playerBar = visibleBar(hit);
      } else {
        int fill = visibleBar(projectileFighter);
        if (fill != old.actor.playerBar) pose = old.actor.withBar(fill, 0, -1);
      }
      markCombat(projectileFighter, now);
      if (old.observedAt != now || old.combatant == null || pose != old.actor) {
        snapshot = snapshot.clone();
        snapshot[i] = new Observation(fighter, old.npc, look, pose,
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
    generation++;
    for (Actor actor : actors) identify(actor).generation = generation;
    if (primary != null && view != null && primary.getWorldView() == view) identify(primary).generation = generation;
    identities.values().removeIf(entry -> {
      if (entry.generation != generation) entry.departed();
      if (entry.fought != NO_COMBAT && (now < entry.fought || now - entry.fought > ReplayClip.BEFORE)) {
        entry.fought = NO_COMBAT;
        combatCount--;
      }
      return entry.idle();
    });
  }

  private int distanceToCenter(Actor actor) {
    return actor.getLocalLocation() == null ? Integer.MAX_VALUE : actor.getWorldLocation().distanceTo(center);
  }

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

  private void ensureScene(Player local, WorldPoint position) {
    if (center != null && view == local.getWorldView() && center.distanceTo(position) <= RANGE) return;
    reset();
    center = position;
    view = local.getWorldView();
  }

  Actor shooter(Projectile projectile, Player local) {
    return shooter(new ProjectileCapture.Launch(projectile, 0), local);
  }

  Actor shooter(ProjectileCapture.Launch flight, Player local) {
    if (flight.source != null) return flight.source;
    Actor target = flight.target;
    if (target == null || target == local || target != local.getInteracting()
        || target.getWorldView() != local.getWorldView()) return null;
    WorldPoint origin = flight.from;
    if (origin == null || !origin.equals(local.getWorldLocation())
        && !origin.equals(KillCamRuntime.renderedTile(local))) return null;
    for (Actor actor : actors) {
      if (actor == target || actor.getInteracting() != target) continue;
      if (origin.equals(actor.getWorldLocation()) || origin.equals(KillCamRuntime.renderedTile(actor))) return null;
    }
    return local;
  }

  Shot shot(Projectile projectile, Player local, int cycle) {
    var flight = new ProjectileCapture.Launch(projectile, cycle);
    flight.source = shooter(flight, local);
    return shot(flight, local);
  }

  Shot shot(Projectile projectile, Player local, int cycle, Actor source) {
    var flight = new ProjectileCapture.Launch(projectile, cycle);
    flight.source = source;
    return shot(flight, local);
  }

  Shot shot(ProjectileCapture.Launch flight, Player local) {
    Actor source = flight.source, target = flight.target;
    boolean bossEffect = zulrahEffect(flight.effect) && (target == null || target == local);
    boolean involved = source == local || target == local || key(source) >= 0 || key(target) >= 0;
    if (!involved && !(bossEffect && (source == null || zulrah(source)))) return null;
    WorldPoint position = local.getWorldLocation();
    WorldPoint from = flight.from, to = flight.to;
    if (from == null && source != null) from = source.getWorldLocation();
    if (to == null && target != null) to = target.getWorldLocation();
    if (from == null || to == null || from.distanceTo(position) > PROJECTILE_RANGE
        || to.distanceTo(position) > PROJECTILE_RANGE) return null;
    if (source == local && target instanceof Player) from = KillCamRuntime.renderedTile(local);
    if (!flight.valid() || flight.effect < 0 || flight.effect > 65535) return null;
    boolean npcShot = source instanceof NPC && key(source) >= 0 && !(target instanceof Player && target != local);
    if (bossEffect && !npcShot)
      npcShot = source == null ? zulrahAt(local, from) : matchesOrigin(source, local, from);
    if (!involved && !npcShot) return null;
    Actor other = source == local ? target : target == local ? source : null;
    if (other instanceof Player) {
      ensureScene(local, position);
      projectileFighter = (Player) other;
      if (key(other) < 0) nextRoster = nextSample = 0;
    }
    String combatant = other instanceof Player ? ((Player) other).getName() : null;
    int tracking = Shot.TILE;
    if (target == local) tracking = Shot.LOCAL;
    else if (target != null) {
      if (target == projectileFighter && key(target) < 0) identify(target);
      tracking = key(target);
    }
    return new Shot(0, flight.effect, flight.delay(), flight.duration(), from.getX(), from.getY(), to.getX(), to.getY(),
        combatant, npcShot).tracking(tracking);
  }
}
