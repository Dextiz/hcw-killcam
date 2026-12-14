package se.sandr.killcam;

import java.util.*;
import net.runelite.api.*;
import se.sandr.killcam.cache.definitions.*;
import se.sandr.killcam.cache.definitions.loaders.*;

/** Builds private, lit models from the viewer's cache. Called only on RuneLite's client thread. */
final class SceneModels {
  private static final int HUMAN_READY = 808, HUMAN_WALK = 819, HUMAN_RUN = 824;
  private final Set<Integer> sentTextures = new HashSet<>();

  boolean sendMesh(ReplayEngine.Assets assets, int id, Model model) {
    if (model == null) return true;
    return sendTextures(assets, model) && assets.model(id, model);
  }

  private boolean sendTextures(ReplayEngine.Assets assets, Model model) {
    short[] faces = model.getFaceTextures();
    if (faces != null) {
      for (short material : faces) {
        if (material != -1 && !sendTexture(assets, material & 65535)) return false;
      }
    }
    return true;
  }

  boolean sendTexture(ReplayEngine.Assets assets, int texture) {
    if (sentTextures.contains(texture) || client.getTextureProvider() == null) return true;
    int[] pixels = client.getTextureProvider().load(texture);
    if (pixels == null) return true;
    int size = (int) Math.sqrt(pixels.length);
    if (size == 0 || size * size != pixels.length) return true;
    int side = Math.min(128, size);
    int[] scaled = new int[side * side];
    for (int y = 0; y < side; y++)
      for (int x = 0; x < side; x++)
        scaled[y * side + x] = pixels[(y * size / side) * size + x * size / side];
    if (!assets.texture(texture, side, scaled)) return false;
    sentTextures.add(texture);
    return true;
  }

  final Client client;
  private final Map<Integer, ItemDefinition> items = new HashMap<>();
  private final Map<Integer, KitDefinition> kits = new HashMap<>();
  private final Map<Integer, ObjectDefinition> objects = new HashMap<>();
  private final Map<CacheRequest.Look, Model> players = new HashMap<>();
  private final Map<CacheRequest.Look, Map<Long, CacheRequest.Look>> actionLooks = new IdentityHashMap<>();
  private final Map<Integer, Model> npcs = new HashMap<>();
  private final Map<Long, Model> props = new HashMap<>();
  private final Map<Integer, Animation> sequences = new HashMap<>();
  private final Map<Integer, NpcDefinition> movement = new HashMap<>();
  private final Set<Long> warmedTracks = new HashSet<>();
  private final Set<Integer> reportedWalks = new HashSet<>();
  private final Map<Integer, SpotAnimDefinition> effectDefinitions = new HashMap<>();
  private final Map<Integer, Model> effects = new HashMap<>();

  SceneModels(Client client) {
    this.client = client;
  }

  byte[] config(int group, int id) {
    return client.getIndexConfig().loadData(group, id);
  }

  private ModelData parts(int[] ids) {
    List<ModelData> parts = new ArrayList<>();
    boolean ready = true;
    if (ids == null) return null;
    for (int id : ids)
      if (id >= 0) {
        ModelData data = client.loadModelData(id);
        if (data == null) ready = false;
        else parts.add(data);
      }
    if (!ready || parts.isEmpty()) return null;
    ModelData result =
        parts.size() == 1 ? parts.get(0) : client.mergeModels(parts.toArray(new ModelData[0]));
    ModelData copy = result.shallowCopy().cloneVertices().cloneColors();
    return copy.getFaceTextures() == null ? copy : copy.cloneTextures();
  }

  private static void color(ModelData data, short[] from, short[] to, boolean texture) {
    if (from == null || to == null) return;
    for (int i = 0; i < Math.min(from.length, to.length); i++) {
      if (texture) data.retexture(from[i], to[i]);
      else data.recolor(from[i], to[i]);
    }
  }

  Model player(CacheRequest.Look look) {
    if (look.morph >= 0) return npc(look.morph);
    if (players.containsKey(look)) return players.get(look);
    List<ModelData> worn = new ArrayList<>();
    boolean ready = true;
    for (int slot = 0; slot < look.slots.length; slot++) {
      int raw = look.slots[slot];
      ModelData part = null;
      if (raw >= PlayerComposition.ITEM_OFFSET) {
        int id = raw - PlayerComposition.ITEM_OFFSET;
        ItemDefinition def =
            items.computeIfAbsent(
                id,
                k -> {
                  byte[] b = config(10, k);
                  return b == null ? null : new ItemLoader().load(k, b);
                });
        if (def == null) {
          ready = false;
          continue;
        }
        boolean female = look.gender == 1;
        int[] ids =
            female
                ? new int[] {def.femaleModel0, def.femaleModel1, def.femaleModel2}
                : new int[] {def.maleModel0, def.maleModel1, def.maleModel2};
        if (ids[0] < 0) continue;
        part = parts(ids);
        if (part != null) {
          part.translate(0, female ? def.femaleOffset : def.maleOffset, 0);
          color(
              part,
              def.colorFind,
              look.dyes[slot] != null ? look.dyes[slot] : def.colorReplace,
              false);
          color(
              part,
              def.textureFind,
              look.textures[slot] != null ? look.textures[slot] : def.textureReplace,
              true);
        }
      } else if (raw >= PlayerComposition.KIT_OFFSET) {
        int id = raw - PlayerComposition.KIT_OFFSET;
        KitDefinition def =
            kits.computeIfAbsent(
                id,
                k -> {
                  byte[] b = config(3, k);
                  return b == null ? null : new KitLoader().load(k, b);
                });
        if (def == null) {
          ready = false;
          continue;
        }
        if (def.models == null || def.models.length == 0) continue;
        part = parts(def.models);
        if (part != null) {
          color(part, def.recolorToFind, def.recolorToReplace, false);
          color(part, def.retextureToFind, def.retextureToReplace, true);
        }
      } else continue;
      if (part == null) ready = false;
      else worn.add(part);
    }
    if (!ready || worn.isEmpty()) return null;
    ModelData merged = client.mergeModels(worn.toArray(new ModelData[0]));
    BodyColours.apply(merged, look.colors);
    Model model = merged.light(64, 850, -30, -50, -30);
    players.put(look, model);
    return model;
  }

  Model player(CacheRequest.Look look, CacheRequest.Pose pose) {
    if (!pose.action || pose.seq < 0 || look.morph >= 0) return player(look);
    Animation action = sequences.computeIfAbsent(pose.seq, client::loadAnimation);
    if (action == null) return player(look);
    int left = action.getLeftHandItem(), right = action.getRightHandItem();
    if (left == -1 && right == -1) return player(look);
    long hands = (long) left << 32 | (right & 0xFFFFFFFFL);
    CacheRequest.Look animated = actionLooks.computeIfAbsent(look, key -> new HashMap<>())
        .computeIfAbsent(hands, key -> look.withHandItems(left, right));
    return player(animated);
  }

  Model npc(int id) {
    if (id < 0) return null;
    if (npcs.containsKey(id)) return npcs.get(id);
    NPCComposition def = client.getNpcDefinition(id);
    if (def == null) return null;
    ModelData data = parts(def.getModels());
    if (data == null) return null;
    color(data, def.getColorToReplace(), def.getColorToReplaceWith(), false);
    data.scale(def.getWidthScale(), def.getHeightScale(), def.getWidthScale());
    Model m = data.light(64, 850, -30, -50, -30);
    npcs.put(id, m);
    return m;
  }

  ObjectDefinition object(int id) {
    return objects.computeIfAbsent(
        id,
        k -> {
          byte[] b = config(6, k);
          return b == null ? null : new ObjectLoader().load(k, b);
        });
  }

  int[] objectParts(ObjectDefinition def, int type) {
    int[] models = def.getObjectModels(), types = def.getObjectTypes();
    if (models == null) return null;
    int shape = type == 11 ? 10 : type >= 5 && type <= 8 ? 4 : type;
    if (types == null) return shape == 10 ? models : null;
    for (int i = 0; i < types.length; i++) if (types[i] == shape) return new int[] {models[i]};
    return null;
  }

  Model prop(ObjectDefinition def, int type) {
    long key = ((long) def.getId() << 8) | type;
    if (props.containsKey(key)) return props.get(key);
    ModelData data = parts(objectParts(def, type));
    if (data == null) return null;
    color(data, def.getRecolorToFind(), def.getRecolorToReplace(), false);
    color(data, def.getRetextureToFind(), def.getTextureToReplace(), true);
    data.scale(def.getModelSizeX(), def.getModelSizeHeight(), def.getModelSizeY());
    data.translate(def.getOffsetX(), def.getOffsetHeight(), def.getOffsetY());
    Model m = data.light(64 + def.getAmbient(), 768 + def.getContrast(), -50, -10, -50);
    props.put(key, m);
    return m;
  }

  boolean sendProp(ReplayEngine.Assets assets, CacheRequest.Prop prop, boolean waitForCache) {
    ObjectDefinition definition = object(prop.object);
    if (definition == null) return !waitForCache;
    if (objectParts(definition, prop.type) == null) return true;
    Model model = prop(definition, prop.type);
    if (model == null) return !waitForCache;
    AnimationController animation = observedFrame(prop.sequence, prop.frame);
    if (animation == null && prop.sequence >= 0 && waitForCache) return false;
    return sendMesh(assets, prop.mesh, animation == null ? model : animation.animate(model));
  }

  Model animate(Model base, int id, int frame, int elapsedMs) {
    if (id < 0) return base;
    Animation anim = sequences.computeIfAbsent(id, client::loadAnimation);
    if (anim == null || anim.getNumFrames() <= 0) return base;
    AnimationController action = new AnimationController(client, anim);
    action.setFrame(Math.max(0, Math.min(frame, anim.getNumFrames() - 1)));
    action.tick(Math.max(0, elapsedMs / 20));
    return action.animate(base);
  }

  void warmPose(Model base, CacheRequest.Pose pose) {
    // Maya tracks load a sequence as a unit. Legacy frames can reside in different
    // archives, so still touch each of those before playback. Never retain a posed model.
    if (pose.observed && maya(pose.seq) && (pose.movement < 0 || maya(pose.movement))) {
      long key = ((long) pose.seq << 32) | (pose.movement & 0xFFFFFFFFL);
      if (!warmedTracks.add(key)) return;
    }
    pose(base, pose);
  }

  private boolean maya(int sequence) {
    Animation animation = sequences.computeIfAbsent(sequence, client::loadAnimation);
    return animation != null && animation.isMayaAnim() && animation.getNumFrames() > 0;
  }

  Model pose(Model base, CacheRequest.Pose pose) {
    if (pose.observed) {
      AnimationController primary = observedFrame(pose.seq, pose.frame);
      AnimationController movement = observedFrame(pose.movement, pose.movementFrame);
      if (primary != null) return primary.animate(base, movement);
      return movement == null ? base : movement.animate(base);
    }
    int step = walkWhenMoving(pose);
    if (step >= 0) {
      if (reportedWalks.add(step))
        org.slf4j.LoggerFactory.getLogger(SceneModels.class)
            .info("Replay uses cached movement sequence {}", step);
      return animate(base, step, 0, pose.gait_elapsed);
    }
    if (pose.seq < 0) return base;
    Animation anim = sequences.computeIfAbsent(pose.seq, client::loadAnimation);
    if (anim == null || anim.getNumFrames() <= 0) return base;
    int frame = Math.min(pose.frame, anim.getNumFrames() - 1);
    int[] lengths = anim.getFrameLengths();
    int frameMs = lengths != null && frame < lengths.length ? (lengths[frame] + 1) * 20 : 20;
    // Repeated snapshots bound the phase. If the span exceeds a native keyframe,
    // it may contain a loop, so restart the estimate from the latest observation.
    int elapsed = pose.confirmed >= frameMs ? pose.elapsed - pose.confirmed : pose.elapsed;
    AnimationController action = new AnimationController(client, anim).setFrame(frame);
    if (pose.hold) action.setOnFinished(a -> a.setFrame(-1));
    action.tick(elapsed / 20);
    if (pose.hold && action.getAnimation() == null)
      action = new AnimationController(client, anim).setFrame(anim.getNumFrames() - 1);
    return action.animate(base);
  }

  private AnimationController observedFrame(int id, int frame) {
    if (id < 0) return null;
    Animation anim = sequences.computeIfAbsent(id, client::loadAnimation);
    if (anim == null || anim.getNumFrames() <= 0) return null;
    return new AnimationController(client, anim).setFrame(Math.min(frame, anim.getNumFrames() - 1));
  }

  private int walkWhenMoving(CacheRequest.Pose pose) {
    if (pose.gait == 0) return -1;
    if (pose.npc < 0) {
      if (pose.seq >= 0 && pose.seq != HUMAN_READY) return -1;
      return pose.gait == 2 ? HUMAN_RUN : HUMAN_WALK;
    }
    NpcDefinition def =
        movement.computeIfAbsent(
            pose.npc,
            id -> {
              byte[] data = config(se.sandr.killcam.cache.ConfigType.NPC.getId(), id);
              return data == null
                  ? null
                  : new NpcLoader().configureForRevision(client.getRevision()).load(id, data);
            });
    if (def == null || (pose.seq >= 0 && pose.seq != def.getStandingAnimation())) return -1;
    return pose.gait == 2 && def.getRunAnimation() >= 0
        ? def.getRunAnimation()
        : def.getWalkingAnimation();
  }

  boolean sendEffect(ReplayEngine.Assets assets, CacheRequest.Effect effect, boolean waitForCache) {
    int spot = effect.spot;
    SpotAnimDefinition def =
        effectDefinitions.computeIfAbsent(
            spot,
            id -> {
              byte[] data = config(se.sandr.killcam.cache.ConfigType.SPOTANIM.getId(), id);
              return data == null ? null : new SpotAnimLoader().load(id, data);
            });
    if (def == null) return !waitForCache;
    Model base =
        effects.computeIfAbsent(
            spot,
            id -> {
              ModelData data = parts(new int[] {def.getModelId()});
              if (data == null) return null;
              color(data, def.getRecolorToFind(), def.getRecolorToReplace(), false);
              color(data, def.getTextureToFind(), def.getTextureToReplace(), true);
              return data.light(64 + def.getAmbient(), 850 + def.getContrast(), -30, -50, -30);
            });
    if (base == null) return !waitForCache;
    Model pose;
    if (effect.frame >= 0) {
      AnimationController frame = observedFrame(def.getAnimationId(), effect.frame);
      pose = frame == null ? base : frame.animate(base);
    } else {
      pose = animate(base, def.getAnimationId(), 0, effect.elapsed);
    }
    return sendTextures(assets, pose)
        && assets.model(effect.id, pose, def.getResizeX(), def.getResizeY(), def.getRotaton());
  }
}
