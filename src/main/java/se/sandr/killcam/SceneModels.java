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
    TextureProvider provider = client.getTextureProvider();
    Texture[] table = provider.getTextures();
    Texture material = table != null && texture >= 0 && texture < table.length ? table[texture] : null;
    int direction = material == null ? 0 : material.getAnimationDirection();
    int speed = material == null ? 0 : material.getAnimationSpeed();
    // Start animated materials from their original cache image, not the live client's
    // current animation cycle. The same seek should show the same phase every time.
    int[] pixels = null;
    if (direction > 0 && speed > 0) {
      try {
        pixels = originalTexture(texture, direction, speed, provider.getBrightness());
      } catch (RuntimeException unavailable) {
        // A missing archive or unsupported sprite can still be handled by the provider.
      }
    }
    if (pixels == null) pixels = provider.load(texture);
    if (pixels == null) return true;
    int size = (int) Math.sqrt(pixels.length);
    if (size == 0 || size * size != pixels.length) return true;
    int side = Math.min(128, size);
    int[] scaled = new int[side * side];
    if (size == side) {
      System.arraycopy(pixels, 0, scaled, 0, scaled.length);
    } else {
      for (int y = 0; y < side; y++)
        for (int x = 0; x < side; x++)
          scaled[y * side + x] = pixels[(y * size / side) * size + x * size / side];
    }
    if (!assets.texture(texture, side, scaled, direction, speed)) return false;
    sentTextures.add(texture);
    return true;
  }

  private int[] originalTexture(int texture, int direction, int speed, double brightness) {
    if (client.getRevision() < 233) return null;
    IndexDataBase index = client.getIndex(se.sandr.killcam.cache.IndexType.TEXTURES.getNumber());
    if (index == null) return null;
    byte[] definition = index.loadData(0, texture);
    // Only the simple single-sprite format. Leave composite or unfamiliar entries to the provider.
    if (definition == null || definition.length != 7 || (definition[5] & 255) != direction
        || (definition[6] & 255) != speed) return null;
    int sprite = (definition[0] & 255) << 8 | (definition[1] & 255);
    IndexDataBase sprites = client.getIndexSprites();
    if (sprites == null) return null;
    SpritePixels[] originals = client.getSprites(sprites, sprite, 0);
    if (originals == null || originals.length == 0 || originals[0] == null) return null;
    SpritePixels image = originals[0];
    if (image.getWidth() != 128 || image.getHeight() != 128) return null;
    int[] pixels = image.getPixels();
    if (pixels == null || pixels.length != 128 * 128) return null;
    if (!Double.isFinite(brightness) || brightness <= 0) brightness = ReplayRaster.DEFAULT_BRIGHTNESS;
    int[] gamma = new int[256];
    for (int i = 0; i < 256; i++) gamma[i] = (int)Math.round(255 * Math.pow(i / 255.0, brightness));
    int[] copy = new int[pixels.length];
    for (int i = 0; i < pixels.length; i++) {
      int rgb = pixels[i];
      copy[i] = gamma[rgb >>> 16 & 255] << 16 | gamma[rgb >>> 8 & 255] << 8 | gamma[rgb & 255];
    }
    return copy;
  }

  final Client client;
  private final Map<Integer, ItemDefinition> items = new HashMap<>();
  private final Map<Integer, KitDefinition> kits = new HashMap<>();
  private final Map<Integer, ObjectDefinition> objects = new HashMap<>();
  private final Map<CacheRequest.Look, Model> players = new HashMap<>();
  private final Map<CacheRequest.Look, Map<Long, CacheRequest.Look>> actionLooks = new IdentityHashMap<>();
  private final Map<Integer, Model> npcs = new HashMap<>();
  final Map<Integer, ReplayMenu.Npc> npcOptions = new HashMap<>();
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

  private final Set<Integer> sentPiles = new HashSet<>();

  private ItemDefinition item(int id) {
    return items.computeIfAbsent(id, k -> {
      byte[] b = config(10, k);
      return b == null ? null : new ItemLoader().load(k, b);
    });
  }

  static int pileVariant(int id, long amount, ItemDefinition base) {
    int variant = id;
    if (amount > 1 && base != null && base.countCo != null && base.countObj != null) {
      for (int i = 0; i < base.countCo.length; i++) {
        if (base.countCo[i] > 0 && amount >= base.countCo[i]) variant = base.countObj[i];
      }
    }
    return variant;
  }

  ReplayLootView.Item pile(ReplayEngine.Assets assets, ReplayLoot.Drop drop, boolean wait) {
    if (drop.id >= client.getItemCount()) return new ReplayLootView.Item(drop, null, drop.id);
    ItemComposition composition = client.getItemDefinition(drop.id);
    String name = composition == null ? null : composition.getName();
    ItemDefinition base = item(drop.id);
    int id = pileVariant(drop.id, drop.amount, base);
    if (id < 0 || id >= client.getItemCount()) id = drop.id;
    ReplayLootView.Item result = new ReplayLootView.Item(drop, name, id);
    if (sentPiles.contains(id)) return result;
    ItemDefinition def = id == drop.id ? base : item(id);
    ItemComposition variant = id == drop.id ? composition : client.getItemDefinition(id);
    if (variant == null || def == null) return wait ? null : result;
    ModelData data = parts(new int[]{variant.getInventoryModel()});
    if (data == null) return wait ? null : result;
    data.scale(def.resizeX, def.resizeY, def.resizeZ);
    color(data, def.colorFind, def.colorReplace, false);
    color(data, def.textureFind, def.textureReplace, true);
    Model model = data.light(64 + def.ambient, 768 + def.contrast * 5, -50, -10, -50);
    if (!sendMesh(assets, result.mesh, model)) return null;
    sentPiles.add(id);
    return result;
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
        ItemDefinition def = item(id);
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
    // Older secondary actors have only the active sequence. Its hand overrides
    // are still authoritative even when the action flag was not recorded.
    boolean legacy = !pose.observed && pose.id >= ReplayScene.CROWD_MESH_START;
    if ((!pose.action && !legacy) || pose.seq < 0 || look.morph >= 0) return player(look);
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
    npcOptions.computeIfAbsent(id, key -> ReplayMenu.Npc.from(key, def));
    ModelData data = parts(def.getModels());
    if (data == null) return null;
    color(data, def.getColorToReplace(), def.getColorToReplaceWith(), false);
    NpcDefinition material = definition(id);
    if (material != null) color(data, material.retextureToFind, material.retextureToReplace, true);
    data.scale(def.getWidthScale(), def.getHeightScale(), def.getWidthScale());
    int ambient = material == null ? 0 : material.ambient;
    int contrast = material == null ? 0 : material.contrast;
    Model m = data.light(64 + ambient, 850 + contrast * 5, -30, -50, -30);
    npcs.put(id, m);
    return m;
  }

  private NpcDefinition definition(int id) {
    if (client.getIndexConfig() == null) return null;
    return movement.computeIfAbsent(id, key -> {
      byte[] raw = config(se.sandr.killcam.cache.ConfigType.NPC.getId(), key);
      if (raw == null) return null;
      try {
        // configureForRevision expects the archive revision, not the client build number.
        NpcLoader loader = new NpcLoader();
        if (client.getRevision() < 210) loader.configureForRevision(0);
        return loader.load(key, raw);
      } catch (RuntimeException unsupported) {
        // The API composition still provides the basic geometry and recolours.
        return null;
      }
    });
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
    if (pose.seq >= 0 && (pose.observed || pose.id >= ReplayScene.CROWD_MESH_START)) {
      Animation animation = sequences.computeIfAbsent(pose.seq, client::loadAnimation);
      if (animation != null) {
        int[] lengths = animation.getFrameLengths();
        if (lengths != null && pose.frame >= 0 && pose.frame < lengths.length)
          pose.cycles = Math.max(1, Math.min(65535, lengths[pose.frame]));
      }
    }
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
    NpcDefinition def = definition(pose.npc);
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
