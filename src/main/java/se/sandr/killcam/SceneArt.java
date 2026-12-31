package se.sandr.killcam;

import static java.lang.Math.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import net.runelite.api.*;
import se.sandr.killcam.cache.definitions.*;
import se.sandr.killcam.cache.definitions.loaders.*;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.ReplayRaster.Mapping;
import se.sandr.killcam.ReplayRaster.Mesh;
import se.sandr.killcam.ReplayRaster.Pattern;

@RequiredArgsConstructor
final class SceneArt {
  private static final int ACTOR = -1, EFFECT = -2, GROUND_ITEM = -3;
  private static final int[] PALETTE = new int[65536];
  private static double brightness = .8;

  static void lighting(Client client) {
    var textures = client.getTextureProvider();
    double next = textures == null ? .8 : textures.getBrightness();
    if (next != brightness && next > 0 && next <= 2) {
      brightness = next;
      Arrays.fill(PALETTE, 0);
    }
  }

  @lombok.Value
  static class Pose {
    int type, id, seq, frame, move, step;

    Pose base() { return seq < 0 && frame == 0 ? this : plain(type, id); }
  }

  static Pose plain(int type, int id) { return new Pose(type, id, -1, 0, -1, 0); }
  static Pose item(int id) { return plain(GROUND_ITEM, id); }
  static Pose effect(int id, int frame) { return new Pose(EFFECT, id, -1, max(0, frame), -1, 0); }

  static Pose actor(int id, ActorData a) {
    var m = a.motion;
    return new Pose(ACTOR, id, a.seq, a.frame, m != null && m.action ? m.movement : -1,
        m != null && m.action ? m.frame : 0);
  }

  static Pose prop(ReplayArena.Prop p) { return new Pose(p.key.type, p.model, p.sequence, p.frame, -1, 0); }
  static Pose storm(ReplayArena.Tornado p) { return new Pose(ACTOR, p.id, p.sequence, p.frame, -1, 0); }

  static final class Missing extends RuntimeException {
    Missing() { super(null, null, false, false); }
  }

  private final Client client;
  private final ReplayClip clip;
  private final ReplayScene.World world;
  private final long budget;
  private final ArrayDeque<Integer> cold = new ArrayDeque<>();
  private int retries;
  private final Map<Integer, SpotAnimDefinition> spots = new HashMap<>();
  private final Map<Integer, NPCComposition> npcs = new HashMap<>();
  private final Map<Pose, Model> bases = new LinkedHashMap<>(16, .75f, true);
  private final Map<Integer, Animation> animations = new HashMap<>();

  private byte[] raw(int group, int id) {
    var data = client.getIndexConfig().loadData(group, id);
    if (data == null) throw new Missing();
    return data;
  }

  private ModelData parts(int... ids) {
    if (ids == null || ids.length == 0) return null;
    var list = new ModelData[ids.length];
    int n = 0;
    boolean missing = false;
    for (int id : ids) if (id >= 0) {
      ModelData m = client.loadModelData(id);
      if (m == null) missing = true;
      else list[n++] = m;
    }
    if (missing) throw new Missing();
    if (n == 0) return null;
    ModelData combined = n == 1 ? list[0] : client.mergeModels(Arrays.copyOf(list, n));
    ModelData copy = combined.shallowCopy().cloneVertices().cloneColors();
    return copy.getFaceTextures() == null ? copy : copy.cloneTextures();
  }

  private static ModelData paint(ModelData m, ModelMaterial d, short[] colors, short[] surfaces) {
    short[] f = d.getRecolorToFind(), t = d.getRetextureToFind();
    if (colors == null) colors = d.getRecolorToReplace();
    if (surfaces == null) surfaces = d.getTextureToReplace();
    if (f != null && colors != null)
      for (int i = 0; i < min(f.length, colors.length); i++) m.recolor(f[i], colors[i]);
    if (t != null && surfaces != null)
      for (int i = 0; i < min(t.length, surfaces.length); i++) m.retexture(t[i], surfaces[i]);
    return m;
  }

  private Model player(CacheRequest.Look look) {
    List<ModelData> parts = new ArrayList<>();
    boolean female = look.gender == 1;
    for (int i = 0; i < look.slots.length; i++) {
      int slot = look.slots[i];
      if (slot < PlayerComposition.KIT_OFFSET) continue;
      if (slot < PlayerComposition.ITEM_OFFSET) {
        var kit = new KitDefinition(raw(3, slot - PlayerComposition.KIT_OFFSET));
        var m = parts(kit.models);
        if (m != null) parts.add(paint(m, kit, null, null));
      } else {
        var d = new ItemLoader().load(raw(10, slot - PlayerComposition.ITEM_OFFSET));
        if ((female ? d.femaleModel0 : d.maleModel0) < 0) continue;
        var m = female ? parts(d.femaleModel0, d.femaleModel1, d.femaleModel2)
            : parts(d.maleModel0, d.maleModel1, d.maleModel2);
        m.translate(0, female ? d.femaleOffset : d.maleOffset, 0);
        parts.add(paint(m, d, look.dyes[i], look.textures[i]));
      }
    }
    if (parts.isEmpty()) return null;
    var m = client.mergeModels(parts.toArray(new ModelData[0]));
    BodyColours.apply(m, look.colors);
    return m.light(64, 850, -30, -50, -30);
  }

  private Model npc(int actor, int id) {
    var d = client.getNpcDefinition(id);
    if (d == null) throw new Missing();
    npcs.put(actor, d);
    world.names.put(id, d.getName());
    world.levels.put(id, d.getCombatLevel());
    var m = parts(d.getModels());
    if (m == null) return null;
    short[] f = d.getColorToReplace(), t = d.getColorToReplaceWith();
    if (f != null && t != null) for (int i = 0; i < min(f.length, t.length); i++) m.recolor(f[i], t[i]);
    try {
      var def = new NpcLoader().load(id, raw(9, id));
      return paint(m, def, null, null).light(64 + def.ambient, 850 + 5 * def.contrast, -30, -50, -30);
    } catch (IllegalArgumentException unknown) {
      return m.light(64, 850, -30, -50, -30);
    }
  }

  private Model base(Pose p, Animation seq) {
    int id = p.id;
    switch (p.type) {
      case ACTOR: {
        if (id >= 0) return npc(id, id);
        var look = clip.looks.get(~id);
        if (look.morph >= 0) return npc(id, look.morph);
        if (seq != null) look = look.withHandItems(seq.getLeftHandItem(), seq.getRightHandItem());
        return player(look);
      }
      case EFFECT: {
        var d = spots.get(id);
        var m = parts(d.modelId);
        if (m == null) return null;
        return paint(m, d, null, null).light(64 + d.ambient, 850 + d.contrast, -30, -50, -30);
      }
      case GROUND_ITEM: {
        if (id < 0 || id >= client.getItemCount()) return null;
        var item = client.getItemDefinition(id);
        String name = item.getName();
        if (!PovOptions.named(name) && item.getNote() > 0) {
          int linked = item.getLinkedNoteId();
          if (linked >= 0 && linked < client.getItemCount()) name = client.getItemDefinition(linked).getName();
        }
        if (PovOptions.named(name)) world.items.put(id, name);
        var d = new ItemLoader().load(raw(10, id));
        var m = parts(item.getInventoryModel());
        if (m == null) return null;
        m.scale(d.resizeX, d.resizeY, d.resizeZ);
        return paint(m, d, null, null).light(64 + d.ambient, 768 + 5 * d.contrast, -50, -10, -50);
      }
      default: {
        var d = new ObjectLoader().load(id, raw(6, id));
        if (d.getContouredGround() == 0) world.contoured.set(id);
        int type = p.type == 11 ? 10 : p.type >= 5 && p.type <= 8 ? 4 : p.type;
        int[] models = d.getObjectModels(), types = d.getObjectTypes();
        if (models == null) return null;
        if (types != null) {
          int i = 0;
          while (i < types.length && types[i] != type) i++;
          if (i == types.length) return null;
          models = new int[] {models[i]};
        } else if (type != 10) return null;
        var m = parts(models);
        if (m == null) return null;
        m.scale(d.getModelSizeX(), d.getModelSizeHeight(), d.getModelSizeY());
        m.translate(d.getOffsetX(), d.getOffsetHeight(), d.getOffsetY());
        return paint(m, d, null, null).light(64 + d.getAmbient(), 768 + d.getContrast(), -50, -10, -50);
      }
    }
  }

  private Animation animation(int id) {
    return id < 0 ? null : animations.computeIfAbsent(id, client::loadAnimation);
  }

  private AnimationController at(Animation seq, int frame) {
    return seq == null || seq.getNumFrames() <= 0 ? null
        : new AnimationController(client, seq).setFrame(max(0, min(frame, seq.getNumFrames() - 1)));
  }

  private int extra;
  void load(Pose p, java.util.Deque<Pose> pending) {
    if (world.models.containsKey(p)) return;
    Animation seq = animation(p.type == EFFECT
        ? spots.computeIfAbsent(p.id, k -> new SpotAnimDefinition(raw(13, k))).animationId : p.seq);
    if (p.type == EFFECT && p.frame == 0 && seq != null && world.phases.containsKey(p.id)
        && world.phases.get(p.id) == null && seq.getNumFrames() > 1 && seq.getNumFrames() <= 128
        && extra + seq.getNumFrames() <= 512) {
      var times = new int[seq.getNumFrames()+1];
      int[] lengths = seq.isMayaAnim() ? null : seq.getFrameLengths();
      for (int i = 0; i < times.length-1; i++) {
        times[i+1] = times[i]+20*(lengths == null ? 1 : max(1, lengths[i]));
        if (i > 0) pending.add(effect(p.id, i));
      }
      world.phases.put(p.id, times);
      extra += times.length-1;
    }
    boolean swap = p.type == ACTOR && p.id < 0 && seq != null
        && (seq.getLeftHandItem() != -1 || seq.getRightHandItem() != -1);
    Pose key = swap ? new Pose(ACTOR, p.id, p.seq, 0, -1, 0) : p.base();
    Model model = bases.computeIfAbsent(key, k -> base(k, swap ? seq : null));
    if (bases.size() > 16) bases.remove(bases.keySet().iterator().next());
    if (model == null) return;
    var primary = at(seq, p.frame);
    var motion = at(animation(p.move), p.step);
    if (primary != null) model = primary.animate(model, motion);
    else if (motion != null) model = motion.animate(model);
    save(p, model);
  }

  Pattern texture(int id) {
    return world.textures.computeIfAbsent(id, k -> {
      Pattern image = new Pattern(sample(client, k));
      if (world.textures.size() < 32 && !read(k, image)) cold.add(k);
      return image;
    });
  }

  boolean ready(long end) {
    for (int n = cold.size(); n > 0 && System.nanoTime() < end; n--) {
      int id = cold.remove();
      if (!read(id, world.textures.get(id))) cold.add(id);
    }
    return cold.isEmpty() || ++retries >= 4;
  }

  private boolean read(int id, Pattern image) {
    try {
      var provider = client.getTextureProvider();
      if (provider == null) return false;
      var table = provider.getTextures();
      if (table == null || id >= table.length || table[id] == null) return false;
      var pixels = provider.load(id);
      if (pixels == null) return false;
      long cost = 512L + 16L * pixels.length / 3;
      if ((pixels.length == 16384 || pixels.length == 4096) && world.bytes + cost <= budget) {
        image.load(pixels.clone(), table[id].getAnimationDirection(), table[id].getAnimationSpeed());
        world.bytes += cost;
      }
    } catch (RuntimeException unavailable) {}
    return true;
  }

  private void save(Pose key, Model m) {
    if (m == null) return;
    int n = m.getVerticesCount(), f = m.getFaceCount();
    Mesh base = world.models.get(key.base());
    if (n <= 0 || f <= 0 || n > 65535 || f > 131072) return;
    long cost = 192L + 6L * n;
    if (world.bytes + cost > budget) { world.complete = false; return; }
    var xyz = new short[3*n];
    float[] x = m.getVerticesX(), y = m.getVerticesY(), z = m.getVerticesZ();
    var fx = key.type == EFFECT ? spots.get(key.id) : null;
    var npc = key.type == ACTOR ? npcs.get(key.id) : null;
    float sx = (npc != null ? npc.getWidthScale() : fx != null ? fx.resizeX : 128) / 128f;
    float sy = (npc != null ? npc.getHeightScale() : fx != null ? fx.resizeY : 128) / 128f;
    int turns = fx == null ? 0 : fx.rotation % 360 / 90;
    boolean groundEffect = fx != null;
    int height = 0, radius = 0;
    for (int i = 0; i < n; i++) {
      float u = x[i]*sx, v = y[i]*sy, w = z[i]*sx;
      for (int r = turns; r > 0; r--) {
        float next = -u;
        u = w;
        w = next;
      }
      xyz[3*i] = (short) round(u);
      xyz[3*i+1] = (short) round(v);
      if (groundEffect && abs(v) > 1) groundEffect = false;
      xyz[3*i+2] = (short) round(w);
      height = max(height, -xyz[3*i+1]);
      radius = max(radius, (int) (abs(u) + abs(v) + abs(w)));
    }
    int[] a = m.getFaceIndices1(), b = m.getFaceIndices2(), c = m.getFaceIndices3();
    int[] first = m.getFaceColors1(), middle = m.getFaceColors2(), last = m.getFaceColors3();
    var alpha = m.getFaceTransparencies();
    short[] mat = m.getFaceTextures(), indices = new short[3*f];
    var colors = new int[3*f];
    byte[] faces = mat == null ? null : m.getTextureFaces();
    int[] ta = faces == null ? null : m.getTexIndices1(), tb = faces == null ? null : m.getTexIndices2(),
        tc = faces == null ? null : m.getTexIndices3();
    List<Mapping> mapped = null;
    for (int i = 0; i < f; i++) {
      if ((a[i] | b[i] | c[i]) < 0 || max(a[i], max(b[i], c[i])) >= n) return;
      indices[3*i] = (short) a[i];
      indices[3*i+1] = (short) b[i];
      indices[3*i+2] = (short) c[i];
      int opacity = alpha == null ? 255 : 255 - (alpha[i] & 255);
      if (last[i] == -2 || opacity == 0) continue;
      int id = mat == null ? -1 : mat[i];
      if (id >= 0) {
        if (mapped == null) mapped = new ArrayList<>();
        int k = faces == null || i >= faces.length || faces[i] == -1 ? -1 : faces[i] & 255;
        boolean valid = k >= 0 && ta != null && tb != null && tc != null
            && k < ta.length && k < tb.length && k < tc.length
            && (ta[k] | tb[k] | tc[k]) >= 0 && max(ta[k], max(tb[k], tc[k])) < n;
        mapped.add(new Mapping(3*i, texture(id), valid ? ta[k] : a[i], valid ? tb[k] : b[i], valid ? tc[k] : c[i]));
      }
      for (int j = 0; j < 3; j++) {
        int hsl = (j == 0 || last[i] < 0 ? first[i] : j == 1 ? middle[i] : last[i]) & 65535;
        colors[3*i+j] = opacity << 24 | (id < 0 ? palette(hsl) : min(255, 2*hsl));
      }
    }
    if (base != null && Arrays.equals(base.indices, indices)) indices = base.indices;
    else cost += 6L * f;
    if (base != null && Arrays.equals(base.colors, colors)) colors = base.colors;
    else cost += 12L * f;
    Mapping[] maps = mapped == null ? null : mapped.toArray(new Mapping[0]);
    if (maps != null) {
      if (base != null && Arrays.equals(base.maps, maps)) maps = base.maps;
      else cost += 24L + 40L * maps.length;
    }
    if (world.bytes + cost > budget) { world.complete = false; return; }
    world.models.put(key, new Mesh(xyz, indices, colors, height, radius, fx == null ? -1 : fx.modelId, maps, groundEffect));
    world.bytes += cost;
  }

  private static int sample(Client client, int id) {
    try {
      int color = client.getTextureProvider().getDefaultColor(id);
      if (color > 0) return palette(color & 65535);
    } catch (RuntimeException unavailable) {}
    return 0x9c9486;
  }

  static int palette(int h) {
    if (PALETTE[h] != 0) return PALETTE[h];
    float hue = ((h >> 10) + .5f) * 6 / 64, light = (h & 127) / 128f, sat = ((h >> 7 & 7) + .5f) / 8;
    float a = sat * min(light, 1 - light);
    return PALETTE[h] = channel(hue, light, a) << 16
        | channel((hue + 4) % 6, light, a) << 8 | channel((hue + 2) % 6, light, a);
  }

  private static int channel(float hue, float light, float a) {
    return (int) (255 * pow(light + a * ReplayRaster.clamp(abs(hue - 3) - 1.5f, -.5f, .5f) * 2, brightness));
  }
}
