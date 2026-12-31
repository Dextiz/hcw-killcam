package se.sandr.killcam;

import static se.sandr.killcam.PovProjectiles.*;
import static net.runelite.api.gameval.SpotanimID.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import net.runelite.api.*;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.SpotanimID;
import se.sandr.killcam.KillCamRuntime.ShotData;
import se.sandr.killcam.ReplayCrowd.Shot;
import static java.lang.Math.*;

@RequiredArgsConstructor(access = lombok.AccessLevel.PACKAGE)
final class ProjectileCapture {
  private static boolean spell(int id, int first, int last) {
    return id >= first && id <= last && (id - first) % 3 == 0;
  }

  private static final int NONE = Integer.MIN_VALUE, FALLBACK_LIMIT = 32, RETRY_LIMIT = 4;
  interface Listener { void record(ShotData shot, Shot crowd, NPC opponent); }
  private final ReplayCrowdCapture crowd;
  private final Listener listener;
  private final IdentityHashMap<Projectile, Entry> entries = new IdentityHashMap<>();
  private int retryCount, measuredCount, key, last = NONE;
  private int scanCycle = NONE, scanLimit;
  private final List<Projectile> scan = new ArrayList<>();
  private boolean available;
  private final int[] point = new int[8];

  private static final class Entry {
    int recordedEnd = NONE;
    Player retry;
    int key, start, effect, seen, sampled, measuredEnd;
    boolean idle() { return recordedEnd == NONE && retry == null && key == 0; }
  }

  static final class Launch {
    final Projectile projectile;
    final int start, end, effect, cycle;
    Actor source;
    final Actor target;
    final WorldPoint from, to;

    Launch(Projectile projectile, int cycle) {
      this.projectile = projectile;
      this.cycle = cycle;
      start = projectile.getStartCycle();
      end = projectile.getEndCycle();
      effect = projectile.getId();
      source = projectile.getSourceActor();
      target = projectile.getTargetActor();
      from = projectile.getSourcePoint();
      to = projectile.getTargetPoint();
    }

    boolean startsAt(Actor actor) {
      return from != null && (from.equals(actor.getWorldLocation()) || from.equals(KillCamRuntime.renderedTile(actor)));
    }

    Actor opponent(Player player) { return source == player ? target : target == player ? source : null; }

    boolean zulrah() {
      return effect == SpotanimID.SNAKEBOSS_ORB || effect == SpotanimID.SNAKEBOSS_DOUBLE_ORB
          || effect == SpotanimID.SNAKEBOSS_FIREBALL || effect == SpotanimID.SNAKEBOSS_EGG;
    }

    boolean waitForTarget(Player player) {
      return source == player && target == null && cycle <= start && start - cycle <= 250
          && end > start + 1 && (spell(effect - 1, WINDBOLT_CASTING, EARTHBLAST_CASTING)
              || spell(effect - 1, FIREWAVE_CASTING, EARTHWAVE_CASTING));
    }

    int delay() { return (start - cycle) * CYCLE; }
    int duration() { return (end - start) * CYCLE; }
    boolean valid() {
      return end - start > 0 && end - start <= 5000 / CYCLE
          && start - cycle >= -5000 / CYCLE && start - cycle <= 5000 / CYCLE;
    }
  }

  synchronized int pending() { return retryCount; }
  private boolean recorded(Projectile p) {
    Entry e = entries.get(p);
    return e != null && e.recordedEnd != NONE;
  }
  private Entry entry(Projectile p) { return entries.computeIfAbsent(p, ignored -> new Entry()); }

  synchronized void reset() {
    entries.clear();
    retryCount = 0;
    suspend();
  }

  synchronized void suspend() {
    entries.values().removeIf(e -> { e.key = 0; return e.idle(); });
    measuredCount = 0;
    last = NONE;
    beginTick();
  }

  synchronized void retire(int cycle) {
    entries.values().removeIf(e -> {
      if (e.recordedEnd < cycle) e.recordedEnd = NONE;
      return e.idle();
    });
  }

  synchronized void beginTick() {
    scanCycle = NONE;
    scan.clear();
  }

  private List<Projectile> scan(Client client, int cycle, int limit) {
    if (scanCycle != cycle || scanLimit < limit) {
      var shots = client.getProjectiles();
      scanCycle = cycle;
      scanLimit = limit;
      scan.clear();
      available = shots != null;
      if (available) for (Projectile p : shots) {
        if (scan.size() == limit) break;
        scan.add(p);
      }
    }
    return available ? scan : null;
  }

  synchronized void fallback(Client client, Player player, boolean zulrah) {
    int cycle = client.getGameCycle(), count = 0;
    var shots = scan(client, cycle, FALLBACK_LIMIT);
    if (shots == null) return;
    Actor target = player.getInteracting();
    for (Projectile p : shots) {
      if (++count > FALLBACK_LIMIT) break;
      if (p == null || recorded(p)) continue;
      Launch flight = new Launch(p, cycle);
      if (flight.end <= cycle) continue;
      if (flight.target == player || zulrah && flight.zulrah() || flight.source == player
          || flight.target == null && flight.source instanceof NPC && crowd.key(flight.source) >= 0
          || target != null && flight.target == target && flight.source == null) capture(flight, player);
    }
  }

  synchronized void retry(Player player, int cycle) {
    if (retryCount == 0) return;
    var ready = new ArrayList<Launch>(retryCount);
    for (var item : entries.entrySet()) {
      Entry e = item.getValue();
      if (e.retry == null) continue;
      Projectile p = item.getKey();
      if (e.retry == player && e.recordedEnd == NONE && p.getEndCycle() > cycle) {
        if (cycle <= p.getStartCycle()) continue;
        ready.add(new Launch(p, cycle));
      }
      e.retry = null;
      retryCount--;
    }
    entries.values().removeIf(Entry::idle);
    for (Launch flight : ready) capture(flight, player);
  }

  synchronized void moved(Projectile p, Player player, int cycle) {
    if (!recorded(p)) capture(new Launch(p, cycle), player);
  }

  private void capture(Launch flight, Player player) {
    flight.source = crowd.shooter(flight, player);
    Projectile p = flight.projectile;
    Entry e = entries.get(p);
    if (flight.waitForTarget(player) && (retryCount < RETRY_LIMIT || e != null && e.retry != null)) {
      e = entry(p);
      if (e.retry == null) retryCount++;
      e.retry = player;
      return;
    }
    Actor opponent = flight.opponent(player);
    Shot crowded = opponent instanceof NPC ? null : crowd.shot(flight, player);
    ShotData shot = primary(flight, player, crowded);
    if (shot == null && opponent instanceof NPC) crowded = crowd.shot(flight, player);
    if (shot == null && (crowded == null || !crowded.npcShot && flight.source == null
        && (flight.zulrah() || flight.target != null && flight.target != player))) return;
    entry(p).recordedEnd = flight.end;
    if (shot != null) listener.record(shot, null, opponent instanceof NPC ? (NPC) opponent : null);
    else if (crowd.acceptShot(flight.cycle)) listener.record(null, crowded, null);
  }

  static ShotData primary(Launch flight, Player player, Shot observed) {
    Actor opponent = flight.opponent(player);
    WorldPoint other;
    if (opponent instanceof NPC) other = KillCamRuntime.renderedTile(opponent);
    else if (flight.source == null && flight.target == player && observed != null && observed.npcShot) other = flight.from;
    else return null;
    var pos = KillCamRuntime.renderedTile(player);
    if (pos.distanceTo(other) > 24 || !flight.valid()) return null;
    ShotData shot = new ShotData();
    shot.id = flight.effect;
    shot.dx = other.getX() - pos.getX();
    shot.dy = other.getY() - pos.getY();
    shot.outgoing = flight.source == player;
    shot.delay = flight.delay();
    shot.duration = flight.duration();
    return shot;
  }

  synchronized void tick(Client client, PovTrack.Buffer buffer, long t, Player player, LocalPoint pos, int floor) {
    try {
      var view = player.getWorldView();
      if (view == null || !view.isTopLevel()) { suspend(); return; }
      int cycle = client.getGameCycle();
      observe(scan(client, cycle, MAX_ACTIVE), cycle, player.getWorldLocation().getPlane(),
          pos.getX(), pos.getY(), floor, t, buffer);
    } catch (RuntimeException unavailable) {
      suspend();
    }
  }

  synchronized void observe(Iterable<Projectile> shots, int cycle, int plane, int x, int y, int floor,
      long t, PovTrack.Buffer buffer) {
    if (cycle == last) return;
    if (cycle < last || shots == null) suspend();
    last = cycle;
    if (shots == null) return;
    entries.values().removeIf(e -> {
      if (e.key != 0 && (cycle > e.measuredEnd || cycle - e.seen > 2)) {
        e.key = 0;
        measuredCount--;
      }
      return e.idle();
    });
    int scanned = 0;
    for (Projectile p : shots) {
      if (++scanned > MAX_ACTIVE) break;
      if (p == null) continue;
      int start = p.getStartCycle(), duration = p.getEndCycle() - start, age = cycle - start;
      if (age < 0 || age > duration || duration < 1 || duration > 250
          || p.getSourceLevel() != plane || p.getTargetLevel() != plane) continue;
      int effect = p.getId();
      Entry h = entries.get(p);
      if (h != null && h.key != 0) {
        if (h.start == start && h.effect == effect) {
          h.measuredEnd = start + duration;
          h.seen = cycle;
          if (cycle - h.sampled < 2 && age < duration - 1) continue;
        } else {
          h.key = 0;
          measuredCount--;
          if (h.idle()) entries.remove(p);
        }
      }
      double px = p.getX(), py = p.getY(), dz = floor - p.getZ();
      if (!Double.isFinite(px + py + dz) || px == 0 && py == 0 || abs(px - x) > RANGE
          || abs(py - y) > RANGE || abs(dz) > 4096 || effect < 0 || effect > 65535) continue;
      if (h == null || h.key == 0) {
        if (measuredCount >= MAX_ACTIVE) continue;
        h = entry(p);
        h.key = key = key % 65535 + 1;
        h.start = start;
        h.effect = effect;
        h.measuredEnd = start + duration;
        measuredCount++;
      }
      h.sampled = h.seen = cycle;
      point[KEY] = h.key;
      point[EFFECT] = effect;
      point[AGE] = age;
      point[LIFE] = duration;
      point[X] = (int) round(px - x);
      point[Y] = (int) round(py - y);
      point[Z] = (int) round(dz);
      point[YAW] = p.getOrientation() & 2047;
      buffer.put(PovTrack.PROJECTILE, t, point);
    }
  }
}
