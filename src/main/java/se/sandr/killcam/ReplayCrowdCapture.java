package se.sandr.killcam;

import static se.sandr.killcam.ReplayCrowd.*;
import static se.sandr.killcam.KillCamRuntime.renderedTile;

import java.util.*;
import net.runelite.api.*;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.NpcID;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.NpcData;
import se.sandr.killcam.ProjectileCapture.Launch;
import se.sandr.killcam.ReplayPrecision.Spot;

final class ReplayCrowdCapture {
  private static final int RANGE = 12;
  private static final Observation[] EMPTY = {};
  private static final long NO_COMBAT = Long.MIN_VALUE;

  private static final class Entry {
    int key = -1, generation;
    long fought = NO_COMBAT;
    Observation previous;

    boolean recent(long now) { return fought != NO_COMBAT && now >= fought && now - fought <= ReplayClip.BEFORE; }
    boolean idle() { return key < 0 && fought == NO_COMBAT; }
  }

  private final IdentityHashMap<Actor, Entry> identities = new IdentityHashMap<>();
  private final ArrayList<Actor> actors = new ArrayList<>(ACTOR_LIMIT);
  private final int[] priorities = new int[ACTOR_LIMIT];
  private final ArrayDeque<Integer> shotCycles = new ArrayDeque<>();
  private int nextKey, combatCount, generation;
  private long nextSample, nextRoster;
  private WorldView view;
  private WorldPoint center;
  private NPC pinned;
  private Player fighter;
  private Observation[] snapshot = EMPTY;

  void reset() {
    identities.clear();
    combatCount = 0;
    actors.clear();
    shotCycles.clear();
    center = null;
    view = null;
    pinned = null;
    fighter = null;
    nextSample = nextRoster = 0;
    snapshot = EMPTY;
  }

  boolean needsSample(long now) { return !actors.isEmpty() && now >= nextSample; }
  void rosterChanged() { nextRoster = 0; }
  void sampleChanged() { nextSample = 0; }

  int key(Actor actor) {
    var entry = identities.get(actor);
    return entry == null ? -1 : entry.key;
  }

  private Entry identify(Actor actor) {
    var entry = identities.computeIfAbsent(actor, ignored -> new Entry());
    if (entry.key < 0) entry.key = nextKey++ & 65535;
    return entry;
  }

  void recordDots(PovDots dots, int team, PovTrack.Buffer out, long t) {
    dots.read(identities, e -> e.key, team, out, t);
  }

  boolean acceptShot(int cycle) {
    while (!shotCycles.isEmpty() && cycle - shotCycles.getFirst() > ReplayClip.LENGTH / 20) shotCycles.removeFirst();
    return shotCycles.size() < MAX_SHOTS && shotCycles.add(cycle);
  }

  static boolean relevantHit(Player local, Player target, boolean mine) {
    return local != null && target != null && target != local && target.getWorldView() == local.getWorldView()
        && (mine || local.getInteracting() == target || target.getInteracting() == local)
        && distance(target, local.getWorldLocation()) <= RANGE;
  }

  boolean recentlyFought(Player target, long now) {
    var entry = identities.get(target);
    return entry != null && entry.recent(now) && target.getWorldView() == view;
  }

  private void markCombat(Entry entry, long now) {
    if (entry.fought == NO_COMBAT) {
      if (combatCount < 2 * PLAYER_LIMIT) combatCount++;
      else {
        Entry oldest = null;
        for (var candidate : identities.values())
          if (candidate.fought != NO_COMBAT && (oldest == null || candidate.fought < oldest.fought)) oldest = candidate;
        oldest.fought = NO_COMBAT;
        identities.values().removeIf(Entry::idle);
      }
    }
    entry.fought = now;
  }

  int playerTarget(Player player, Observation[] observed) {
    int id = key(player);
    if (id >= 0) for (var member : observed)
      if (member.key == id && member.look != null) return id;
    return -1;
  }

  private void locate(Player local, WorldPoint position) {
    if (center != null && view == local.getWorldView() && center.distanceTo(position) <= RANGE) return;
    reset();
    center = position;
    view = local.getWorldView();
  }

  private void focus(Player player) {
    fighter = player;
    if (key(player) < 0) nextRoster = nextSample = 0;
  }

  Observation[] sample(Player local, NPC primary, NpcData pose, long now, int cycle, Player hit) {
    WorldPoint position = local.getWorldLocation();
    locate(local, position);
    if (hit != null) focus(hit);
    if (primary != pinned) {
      pinned = primary;
      nextRoster = nextSample = 0;
    }
    if (now >= nextRoster) {
      center = position;
      elect(local, now);
      if (actors.isEmpty() && snapshot.length > 0) nextSample = 0;
      nextRoster = now + 1200;
    }
    if (now < nextSample) {
      if (fighter == null) return snapshot;
      var entry = identities.get(fighter);
      if (entry != null && entry.previous != null && (hit == null
          || hit.getWorldView() == view && distance(hit, position) <= RANGE)) {
        for (int i = 0; i < snapshot.length; i++) if (snapshot[i] == entry.previous) {
          var update = player(fighter, entry, now, cycle, null, hit == null);
          if (update == null) break;
          if (update != snapshot[i]) {
            snapshot = snapshot.clone();
            snapshot[i] = update;
          }
          fighter = null;
          return snapshot;
        }
      }
    }
    nextSample = now + SAMPLE_MS;
    var observed = actors.isEmpty() ? EMPTY : new Observation[actors.size()];
    int size = 0;
    for (Actor actor : actors) {
      if (distance(actor, position) > RANGE || actor.getWorldView() != view) continue;
      var entry = identities.get(actor);
      if (actor instanceof NPC) {
        boolean shared = actor == primary && pose != null;
        int id = shared ? pose.id : KillCamRuntime.resolvedNpcModel((NPC) actor);
        if (id < 0) continue;
        var motion = shared ? pose.actor.coarse() : ActorData.from(actor, false);
        if (!shared) motion.spots = effects(actor, cycle);
        observed[size++] = new Observation(entry.key, id, null, motion, null, now);
      } else {
        var member = player((Player) actor, entry, now, cycle, local, false);
        if (member != null) observed[size++] = member;
      }
    }
    fighter = null;
    return snapshot = size == observed.length ? observed : Arrays.copyOf(observed, size);
  }

  // A focused hit or projectile keeps the roster label and combat level.
  private Observation player(Player player, Entry entry, long now, int cycle,
      Player local, boolean barOnly) {
    var previous = entry.previous;
    String label = previous == null ? null : previous.localLabel;
    CacheRequest.Look look = previous == null ? null : previous.look;
    ActorData pose;
    if (barOnly) {
      pose = previous.actor;
      int bar = visibleBar(player);
      if (bar != pose.playerBar) pose = pose.withBar(bar, 0, -1);
      else if (previous.observedAt == now && previous.combatant != null) return previous;
    } else {
      var composition = player.getPlayerComposition();
      if (composition == null) return null;
      look = reuseLook(composition, look);
      pose = ActorData.from(player, true);
      pose.spots = effects(player, cycle);
    }
    boolean involved = true, fighting = player == fighter;
    int level;
    if (local == null) level = previous.combatLevel;
    else {
      if (label == null) label = ReplayNames.player(player.getName());
      level = player.getCombatLevel();
      boolean attacking = player.getInteracting() == local, targeted = local.getInteracting() == player;
      involved = attacking || targeted;
      if (attacking && (pose.motion != null ? pose.motion.action : player.getAnimation() >= 0)
          || targeted && local.getAnimation() >= 0)
        fighting |= player.getHealthRatio() >= 0 || local.getHealthRatio() >= 0;
      fighting &= label != null;
    }
    if (fighting) markCombat(entry, now);
    if (!barOnly && (involved || entry.recent(now))) pose.playerBar = visibleBar(player);
    return entry.previous = new Observation(entry.key, -1, look, pose, fighting ? label : null, now, label, level);
  }

  static CacheRequest.Look reuseLook(PlayerComposition composition, CacheRequest.Look previous) {
    return previous != null && previous.matches(composition) ? previous : CacheRequest.Look.from(composition);
  }

  static int visibleBar(Player player) {
    int ratio = player.getHealthRatio();
    if (ratio < 0) return -1;
    int scale = player.getHealthScale();
    if (scale <= 0 || ratio > scale) return -1;
    return Math.max(ratio > 0 ? 1 : 0, (int) (ratio * (long) ReplayPrecision.BAR_WIDTH / scale));
  }

  private static Spot[] effects(Actor actor, int cycle) {
    var effects = actor.getSpotAnims();
    if (effects == null) return null;
    Spot[] active = null;
    int count = 0;
    for (ActorSpotAnim spot : effects) {
      int id = spot.getId(), frame = spot.getFrame(), height = spot.getHeight();
      if (spot.getStartCycle() > cycle || id < 0 || id > 65535 || frame < 0 || frame > 65535
          || height < -4096 || height > 4096) continue;
      if (active == null) active = new Spot[ReplayPrecision.MAX_SPOTS];
      active[count++] = new Spot(id, frame, height);
      if (count == active.length) return active;
    }
    return count == 0 ? null : Arrays.copyOf(active, count);
  }

  // Keys are assigned only after both bounded selections are stable.
  private void elect(Player local, long now) {
    actors.clear();
    if (view != null) {
      for (NPC npc : view.npcs()) {
        int distance = distance(npc, center);
        if (distance <= RANGE) select(npc, npc == pinned ? -1 : distance, 0, NPC_LIMIT);
      }
      int start = actors.size();
      Actor target = local.getInteracting();
      for (Player player : view.players()) {
        if (player == local || player.getPlayerComposition() == null) continue;
        int distance = distance(player, center);
        if (distance > RANGE) continue;
        boolean involved = player == fighter || player == target || player.getInteracting() == local;
        select(player, player == fighter ? -1 : involved ? distance : RANGE + 1 + distance, start, PLAYER_LIMIT);
      }
    }
    generation++;
    for (Actor actor : actors) identify(actor).generation = generation;
    if (pinned != null && view != null && pinned.getWorldView() == view) identify(pinned).generation = generation;
    identities.values().removeIf(entry -> {
      if (entry.generation != generation) {
        entry.key = -1;
        entry.previous = null;
      }
      if (entry.fought != NO_COMBAT && !entry.recent(now)) {
        entry.fought = NO_COMBAT;
        combatCount--;
      }
      return entry.idle();
    });
  }

  private static int distance(Actor actor, WorldPoint center) {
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

  static boolean zulrah(Actor actor) {
    if (!(actor instanceof NPC)) return false;
    int id = ((NPC) actor).getId();
    return id == NpcID.SNAKEBOSS_BOSS_RANGED || id == NpcID.SNAKEBOSS_BOSS_MAGIC
        || id == NpcID.SNAKEBOSS_BOSS_MELEE;
  }

  private static boolean matchesOrigin(Actor npc, Player local, WorldPoint from) {
    if (!zulrah(npc) || npc.getWorldView() != local.getWorldView()) return false;
    var area = npc.getWorldArea();
    return area != null && area.contains(from);
  }

  private boolean zulrahAt(Player local, WorldPoint from) {
    if (matchesOrigin(pinned, local, from) || matchesOrigin(local.getInteracting(), local, from)) return true;
    for (Actor actor : actors) if (matchesOrigin(actor, local, from)) return true;
    return false;
  }

  Actor shooter(Launch flight, Player local) {
    if (flight.source != null) return flight.source;
    Actor target = flight.target;
    if (target == local) {
      Actor shooter = null;
      for (Actor actor : actors) if (actor.getInteracting() == local && flight.startsAt(actor)) {
        if (shooter != null || !(actor instanceof Player) || actor.getWorldView() != local.getWorldView()) return null;
        shooter = actor;
      }
      return shooter;
    }
    if (target == null || target != local.getInteracting()
        || target.getWorldView() != local.getWorldView() || !flight.startsAt(local)) return null;
    for (Actor actor : actors)
      if (actor != target && actor.getInteracting() == target && flight.startsAt(actor)) return null;
    return local;
  }

  Shot shot(Launch flight, Player local) {
    Actor source = flight.source, target = flight.target;
    boolean boss = flight.zulrah() && (target == null || target == local);
    boolean involved = source == local || target == local || key(source) >= 0 || key(target) >= 0;
    if (!involved && !(boss && (source == null || zulrah(source)))) return null;
    WorldPoint position = local.getWorldLocation();
    WorldPoint from = flight.from, to = flight.to;
    if (from == null && source != null) from = source.getWorldLocation();
    if (to == null && target != null) to = target.getWorldLocation();
    if (from == null || to == null || from.distanceTo(position) > 24 || to.distanceTo(position) > 24) return null;
    if (source == local && target instanceof Player) from = renderedTile(local);
    if (!flight.valid() || flight.effect < 0 || flight.effect > 65535) return null;
    boolean npcShot = source instanceof NPC && key(source) >= 0 && !(target instanceof Player && target != local);
    if (boss && !npcShot)
      npcShot = source == null ? zulrahAt(local, from) : matchesOrigin(source, local, from);
    if (!involved && !npcShot) return null;
    Actor other = flight.opponent(local);
    String combatant = null;
    if (other instanceof Player) {
      locate(local, position);
      focus((Player) other);
      combatant = ((Player) other).getName();
    }
    int tracking = target == local ? Shot.LOCAL : target == null ? Shot.TILE
        : target == fighter ? identify(target).key : key(target);
    return new Shot(0, flight.effect, flight.delay(), flight.duration(), from.getX(), from.getY(), to.getX(), to.getY(),
        combatant, npcShot, tracking);
  }
}
