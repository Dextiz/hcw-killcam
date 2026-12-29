package se.sandr.killcam;

import static se.sandr.killcam.ReplayArena.*;
import static se.sandr.killcam.ReplayGround.RADIUS;
import java.util.*;
import java.util.List;
import net.runelite.api.*;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;

final class ReplayArenaCapture extends ReplayObjectsCapture {
  ReplayArenaCapture() { super(true); }
  private final List<Tornado> tornadoes = new ArrayList<>();
  private final List<Impact> impacts = new ArrayList<>();
  private final long[] priority = new long[MAX_IMPACTS];
  private Snapshot current = Snapshot.EMPTY;
  private int cycle;

  Snapshot current() { return current; }

  @Override void reset() {
    super.reset();
    current = Snapshot.EMPTY;
    tornadoes.clear();
    impacts.clear();
  }

  void sceneObjectChanged(TileObject object) { changed(object); }

  boolean sample(Client client, Player player, NPC opponent) {
    var view = player.getWorldView();
    var point = player.getLocalLocation();
    if (view == null || point == null || view.getScene() == null) return false;
    int plane = player.getWorldLocation().getPlane();
    var position = WorldPoint.fromLocal(view, point.getX(), point.getY(), plane);
    var props = sample(client, view, point, plane, position);
    tornadoes.clear();
    for (NPC npc : view.npcs()) {
      int id = npc.getId();
      if (!tornado(id) || npc.getWorldLocation().distanceTo(position) > RADIUS) continue;
      var local = npc.getLocalLocation();
      if (local == null) continue;
      int seq = npc.getAnimation();
      int frame = seq >= 0 ? npc.getAnimationFrame() : npc.getPoseAnimationFrame();
      tornadoes.add(new Tornado(npc.getIndex(), id, originX + local.getX(), originY + local.getY(),
          npc.getCurrentOrientation() & 2047, seq < 0 ? npc.getPoseAnimation() : seq, Math.max(0, frame)));
      if (tornadoes.size() == MAX_TORNADOES) break;
    }
    if (tornadoes.size() > 1) tornadoes.sort(Comparator.comparingInt(t -> t.index));

    impacts.clear();
    cycle = client.getGameCycle();
    effects(player, point);
    if (opponent != null && opponent.getWorldView() == view && opponent.getWorldLocation().getPlane() == plane)
      effects(opponent, opponent.getLocalLocation());
    int reserved = impacts.size();
    var graphics = view.getGraphicsObjects();
    if (graphics != null) for (GraphicsObject effect : graphics) {
      if (reserved == MAX_IMPACTS) break;
      if (effect.finished() || effect.getLevel() != plane || effect.getStartCycle() > cycle) continue;
      int id = effect.getId(), frame = effect.getAnimationFrame();
      if (id < 0 || frame < 0) continue;
      var local = effect.getLocation();
      if (local == null || Math.abs(local.getSceneX() - point.getSceneX()) > RADIUS
          || Math.abs(local.getSceneY() - point.getSceneY()) > RADIUS) continue;
      int dx = local.getX() - point.getX(), dy = local.getY() - point.getY();
      long rank = (long) (dx*dx + dy*dy) << 32 | (long) local.getX() << 16 | local.getY();
      int i = impacts.size();
      while (i > reserved && priority[i-1] > rank) i--;
      if (i == MAX_IMPACTS) continue;
      if (impacts.size() == MAX_IMPACTS) impacts.remove(MAX_IMPACTS-1);
      System.arraycopy(priority, i, priority, i+1, impacts.size()-i);
      priority[i] = rank;
      impact(i, local, id, Perspective.getTileHeight(client, local, plane) - effect.getZ(), frame);
    }
    if (floor.equals(current.floor) && props.equals(current.props)
        && tornadoes.equals(current.tornadoes) && impacts.equals(current.impacts)) return false;
    current = new Snapshot(floor, List.copyOf(tornadoes), List.copyOf(impacts), props);
    return true;
  }

  private void effects(Actor actor, LocalPoint position) {
    var effects = position == null ? null : actor.getSpotAnims();
    if (effects == null) return;
    for (ActorSpotAnim anim : effects) {
      if (impacts.size() >= MAX_IMPACTS) break;
      int id = anim.getId(), frame = anim.getFrame();
      if (id >= 0 && frame >= 0 && anim.getStartCycle() <= cycle) impact(impacts.size(), position, id, anim.getHeight(), frame);
    }
  }

  private void impact(int i, LocalPoint point, int id, int height, int frame) {
    impacts.add(i, new Impact(id, originX + point.getX(), originY + point.getY(), height, frame));
  }
}
