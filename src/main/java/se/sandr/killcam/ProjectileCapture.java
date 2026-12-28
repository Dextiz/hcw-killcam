package se.sandr.killcam;

import static se.sandr.killcam.PovProjectiles.*;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.*;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import se.sandr.killcam.KillCamRuntime.ShotData;
import se.sandr.killcam.ReplayCrowd.Shot;

final class ProjectileCapture {
  private static final int NONE = Integer.MIN_VALUE;
  private static final int FALLBACK_LIMIT = 32, RETRY_LIMIT = 4;
  interface Listener { void record(ShotData shot, Shot crowd, NPC opponent); }
  private final ReplayCrowdCapture crowd;
  private final Listener listener;
  private final Map<Projectile, Entry> entries = new IdentityHashMap<>();
  private int retryCount, measuredCount, key, last = NONE;
  private int scanCycle = NONE, scanLimit;
  private List<Projectile> scan;
  private final int[] point = new int[8];

  ProjectileCapture(ReplayCrowdCapture crowd, Listener listener) {
    this.crowd = crowd;
    this.listener = listener;
  }

  ProjectileCapture() { this(new ReplayCrowdCapture(), (a, b, c) -> {}); }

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

    int delay() { return (start - cycle) * CYCLE; }
    int duration() { return (end - start) * CYCLE; }
    boolean valid() { return duration() > 0 && duration() <= 5000 && Math.abs(delay()) <= 5000; }
  }

  synchronized int pending() { return retryCount; }
  synchronized int recorded() { return (int) entries.values().stream().filter(e -> e.recordedEnd != NONE).count(); }
  private boolean recorded(Projectile p) {
    Entry e = entries.get(p);
    return e != null && e.recordedEnd != NONE;
  }
  private Entry entry(Projectile p) { return entries.computeIfAbsent(p, ignored -> new Entry()); }

  synchronized void reset() {
    entries.clear();
    retryCount = measuredCount = 0;
    last = NONE;
    beginTick();
  }

  synchronized void suspend() {
    for (Entry e : entries.values()) e.key = 0;
    measuredCount = 0;
    entries.values().removeIf(Entry::idle);
    last = NONE;
    beginTick();
  }

  synchronized void retire(int cycle) {
    for (Entry e : entries.values()) if (e.recordedEnd < cycle) e.recordedEnd = NONE;
    entries.values().removeIf(Entry::idle);
  }

  synchronized void beginTick() {
    scanCycle = NONE;
    scan = null;
  }

  private List<Projectile> scan(Client client, int cycle, int limit) {
    if (scanCycle == cycle && scanLimit >= limit) return scan;
    var shots = client.getProjectiles();
    scanCycle = cycle;
    scanLimit = limit;
    scan = null;
    if (shots == null) return null;
    scan = new ArrayList<>(limit);
    for (Projectile p : shots) {
      if (scan.size() == limit) break;
      scan.add(p);
    }
    return scan;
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
      if (zulrah && ReplayCrowdCapture.zulrahEffect(flight.effect) || flight.source == player
          || target != null && flight.target == target && flight.source == null) capture(flight, player);
    }
  }

  synchronized void retry(Player player, int cycle) {
    if (retryCount == 0) return;
    List<Launch> ready = new ArrayList<>(RETRY_LIMIT);
    for (var item : entries.entrySet()) {
      Entry e = item.getValue();
      if (e.retry == null) continue;
      Projectile p = item.getKey();
      if (player == null || e.retry != player || e.recordedEnd != NONE || p.getEndCycle() <= cycle) {
        e.retry = null;
        retryCount--;
      } else if (cycle > p.getStartCycle()) {
        e.retry = null;
        retryCount--;
        ready.add(new Launch(p, cycle));
      }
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
    if (flight.source == player && flight.target == null && flight.cycle <= flight.start
        && flight.start - flight.cycle <= 250 && flight.end > flight.start + 1
        && ReplayCasts.boltBlastOrWave(flight.effect - 1)
        && (retryCount < RETRY_LIMIT || e != null && e.retry != null)) {
      e = entry(p);
      if (e.retry == null) retryCount++;
      e.retry = player;
      return;
    }
    ShotData shot = primary(flight, player, null);
    Shot crowded = null;
    if (shot == null) {
      crowded = crowd.shot(flight, player);
      if (flight.source == null && crowded != null && crowded.npcShot)
        shot = primary(flight, player, crowded);
    }
    if (shot == null && (crowded == null || !crowded.npcShot && flight.source == null
        && (ReplayCrowdCapture.zulrahEffect(flight.effect) || flight.target != null && flight.target != player))) return;
    entry(p).recordedEnd = flight.end;
    if (shot == null && !crowd.acceptShot(flight.cycle)) return;
    Actor npc = shot == null ? null : shot.outgoing ? flight.target : flight.source;
    listener.record(shot, shot == null ? crowded : null, npc instanceof NPC ? (NPC) npc : null);
  }

  static ShotData primary(Launch flight, Player player, Shot observed) {
    boolean outgoing = flight.source == player;
    Actor otherActor = outgoing ? flight.target : flight.source;
    if (!outgoing && flight.target != player) return null;
    WorldPoint other;
    if (otherActor instanceof NPC) other = KillCamRuntime.renderedTile(otherActor);
    else if (!outgoing && otherActor == null && observed != null && observed.npcShot) other = flight.from;
    else return null;
    WorldPoint pos = KillCamRuntime.renderedTile(player);
    if (pos.distanceTo(other) > 24 || !flight.valid()) return null;
    ShotData shot = new ShotData();
    shot.id = flight.effect;
    shot.dx = other.getX() - pos.getX();
    shot.dy = other.getY() - pos.getY();
    shot.outgoing = outgoing;
    shot.delay = flight.delay();
    shot.duration = flight.duration();
    return shot;
  }

  synchronized void tick(Client client, PovTrack.Buffer buffer, long t, Player player, LocalPoint pos, int floor) {
    try {
      if (player.getWorldView() == null || !player.getWorldView().isTopLevel()) { suspend(); return; }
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
    for (Entry e : entries.values()) if (e.key != 0 && (cycle > e.measuredEnd || cycle - e.seen > 2)) {
      e.key = 0;
      measuredCount--;
    }
    entries.values().removeIf(Entry::idle);
    int scanned = 0;
    for (Projectile p : shots) {
      if (++scanned > MAX_ACTIVE) break;
      if (p == null) continue;
      int start = p.getStartCycle(), duration = p.getEndCycle() - start, age = cycle - start;
      if (age < 0 || age > duration || duration < 1 || duration > 250
          || p.getSourceLevel() != plane || p.getTargetLevel() != plane) continue;
      int effect = p.getId();
      Entry h = entries.get(p);
      if (h != null && h.key != 0 && (h.start != start || h.effect != effect)) {
        h.key = 0;
        measuredCount--;
        if (h.idle()) entries.remove(p);
      }
      if (h != null && h.key != 0) {
        h.measuredEnd = start + duration;
        h.seen = cycle;
        if (cycle - h.sampled < 2 && age < duration - 1) continue;
      }
      double px = p.getX(), py = p.getY(), dz = floor - p.getZ();
      if (!Double.isFinite(px + py + dz) || px == 0 && py == 0 || Math.abs(px - x) > RANGE
          || Math.abs(py - y) > RANGE || Math.abs(dz) > 4096 || effect < 0 || effect > 65535) continue;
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
      point[X] = (int) Math.round(px - x);
      point[Y] = (int) Math.round(py - y);
      point[Z] = (int) Math.round(dz);
      point[YAW] = p.getOrientation() & 2047;
      buffer.put(PovTrack.PROJECTILE, t, point);
    }
  }
}
