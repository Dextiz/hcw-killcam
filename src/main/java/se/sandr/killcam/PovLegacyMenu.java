package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;

import java.util.Map;

final class PovLegacyMenu {
  final String name;
  final int level, combat;
  final boolean player;
  private static final int ATTACK = PovCapture.verb("Attack"),
      FOLLOW = PovCapture.verb("Follow"),
      TRADE = PovCapture.verb("Trade with"),
      EXAMINE = PovCapture.verb("Examine");

  private PovLegacyMenu(String name, int level, int combat, boolean player) {
    this.name = name;
    this.level = level;
    this.combat = combat;
    this.player = player;
  }

  boolean accepts(int verb) {
    return verb == ATTACK || (player ? verb == FOLLOW || verb == TRADE : verb == EXAMINE);
  }

  static PovLegacyMenu resolve(
      ReplayClip clip,
      int t,
      ReplayMotion local,
      ReplayMotion opponent,
      ReplayCrowdMotion motion,
      ReplayGround land,
      Map<Integer, ReplayMenu.Npc> npcs) {
    PovTrack tape = clip.pov;
    if (tape == null || tape.total(OPTIONS) != 0 || tape.sizes.length >= 6) return null;
    Row menu = tape.row(MENU, t);
    if (menu == null || menu.v.length < 8 || clip.sceneAt(menu.t) != clip.sceneAt(t)) return null;
    int attack = 0, follow = 0, trade = 0, examine = 0;
    for (int i = 5; i < menu.v.length; i += 3) {
      if (menu.v[i + 1] != 0 || menu.v[i + 2] != 0) return null;
      if (menu.v[i] == ATTACK) attack++;
      if (menu.v[i] == FOLLOW) follow++;
      if (menu.v[i] == TRADE) trade++;
      if (menu.v[i] == EXAMINE) examine++;
    }
    boolean player = follow == 1 && trade == 1 && examine == 0;
    boolean npc = attack == 1 && examine == 1 && follow == 0 && trade == 0;
    if (attack > 1 || !player && !npc) return null;
    Row click = tape.row(CLICKS, menu.t);
    if (click == null
        || menu.t - click.t > 150
        || click.v[2] != 3
        || clip.sceneAt(click.t) != clip.sceneAt(menu.t)) return null;
    int x = click.v[0], y = click.v[1];
    if (x < menu.v[0] - 2
        || x > menu.v[0] + menu.v[2] + 2
        || y < menu.v[1] - 2
        || y > menu.v[1] + menu.v[3] + 2) return null;
    int at = menu.t;
    int[] camera = tape.at(CAM, at);
    if (camera.length != 12
        || x < camera[6]
        || y < camera[7]
        || x >= camera[6] + camera[8]
        || y >= camera[7] + camera[9]) return null;
    int scene = clip.sceneAt(at);
    var location = clip.location(scene);
    var state = clip.frames.get(clip.frameAt(at)).state;
    float[] xy = local.position(at, state.actor, location);
    var aim = new Aim(camera, x, y, xy, land);
    int index = clip.crowd.frameAt(at), hits = 0, key = -1, model = -1;
    if (index >= 0) {
      var frame = clip.crowd.frames.get(index);
      if (clip.sceneAt(frame.time) == scene && at - frame.time <= 650) {
        int possible = 0;
        for (int i = 0; i < frame.members.length; i++) {
          var member = frame.members[i];
          if (player != (member.model < 0)) continue;
          if (++possible >= (player ? ReplayCrowd.PLAYER_LIMIT : ReplayCrowd.NPC_LIMIT))
            return null;
          if (npc && state.npc != null && member.key == state.npc.crowdKey) continue;
          var sample = motion.frames[index][i];
          float ax = sample.x(at) - location.x + ReplayGround.RADIUS + .5f;
          float ay = sample.y(at) - location.y + ReplayGround.RADIUS + .5f;
          if (!aim.contains(ax, ay, player)) continue;
          if (++hits > 1) return null;
          key = member.key;
          model = member.model;
        }
      }
    }
    if (npc && state.npc != null) {
      float[] enemy = opponent.position(at, state.npc.actor, location);
      if (aim.contains(enemy[0], enemy[1], false)) {
        if (++hits > 1) return null;
        model = state.npc.id;
      }
    }
    if (hits != 1) return null;
    int combat = ReplayMenu.combat(clip.levels.at(at));
    if (player) {
      String label = ReplayTargets.member(clip, key);
      ReplayNames names = clip.publicTrack || clip.fromRelay ? clip.sharedNames : clip.names;
      return label == null ? null : new PovLegacyMenu(label, names.combat(key), combat, true);
    }
    ReplayMenu.Npc info = npcs.get(model);
    return info == null || info.name == null
        ? null
        : new PovLegacyMenu(info.name, info.level, combat, false);
  }

  private static final class Aim {
    private final double eyeX, eyeY, eyeZ, dx, dy, dz;
    private final ReplayGround land;

    Aim(int[] camera, int x, int y, float[] local, ReplayGround land) {
      this.land = land;
      eyeX = local[0] * 128 + camera[0] * .25;
      eyeY = local[1] * 128 + camera[1] * .25;
      eyeZ = height(local[0], local[1]) + camera[2] * .25;
      double yaw = camera[3] * Math.PI / 8192, pitch = camera[4] * Math.PI / 8192;
      double right = x - camera[6] - camera[8] * .5, vertical = camera[7] + camera[9] * .5 - y;
      double away = vertical * Math.sin(pitch) + camera[5] * Math.cos(pitch);
      dx = right * Math.cos(yaw) - away * Math.sin(yaw);
      dy = right * Math.sin(yaw) + away * Math.cos(yaw);
      dz = vertical * Math.cos(pitch) - camera[5] * Math.sin(pitch);
    }

    private float height(float x, float y) {
      return land == null ? 0 : land.height(x, y);
    }

    boolean contains(float x, float y, boolean player) {
      double ox = eyeX - x * 128, oy = eyeY - y * 128, base = height(x, y);
      double radius = player ? 64 : 88, top = base + (player ? 215 : 285);
      double length = dx * dx + dy * dy;
      double at = length > 1e-6 ? -(ox * dx + oy * dy) / length : 0;
      if (Math.abs(dz) > 1e-6) {
        double a = (base - eyeZ) / dz, b = (top - eyeZ) / dz;
        at = Math.max(Math.min(a, b), Math.min(Math.max(a, b), at));
      } else if (eyeZ < base || eyeZ > top) return false;
      if (at <= 0) return false;
      ox += at * dx;
      oy += at * dy;
      return ox * ox + oy * oy <= radius * radius;
    }
  }
}
