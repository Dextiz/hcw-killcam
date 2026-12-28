package se.sandr.killcam;

import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import net.runelite.api.Client;
import net.runelite.api.Model;
import net.runelite.api.TextureProvider;

final class AssetJob implements BooleanSupplier {
  private static final long SLICE_NANOS = 2_000_000L;
  private final Client client;
  private final CacheRequest request;
  private final ReplayEngine.Assets assets;
  private final SceneModels models;
  private final ReplayLand[] maps;
  private final ReplaySprites sprites;
  private final LongSupplier clock;
  private final long warmUntil, mapUntil, deadline;
  private boolean ready;
  private int warmMap, warmLook, warmPose;
  private boolean missing, missingPlayer, playable;
  private final Set<Integer> crowdNpcs = new HashSet<>();
  private int index, mapIndex, pileIndex;
  private int lowerMap, lowerPlane;
  private ReplayLand lower;
  private long lowerDeadline;
  private long pileDeadline;
  private final ReplayLootView.Item[] loot;
  private int hitsplatIndex, overheadIndex, effectIndex, propIndex;
  private final ModelQueue modelQueue = new ModelQueue(this::sendPose, this::sendEffect, this::sendProp);
  private long next;
  private long spriteDeadline;
  private long effectDeadline, propDeadline;

  AssetJob(Client client, ReplayEngine.Assets assets, CacheRequest r) {
    this(client, assets, r, System::nanoTime);
  }

  AssetJob(Client client, ReplayEngine.Assets assets, CacheRequest r, LongSupplier clock) {
    this.clock = clock;
    long started = clock.getAsLong();
    warmUntil = started + 1_500_000_000L;
    mapUntil = started + 4_000_000_000L;
    deadline = started + 18_000_000_000L;
    this.client = client;
    this.assets = assets;
    request = r;
    loot = new ReplayLootView.Item[r.loot.size()];
    models = new SceneModels(client);
    maps = new ReplayLand[r.maps.length];
    for (int i = 0; i < maps.length; i++) maps[i] = new ReplayLand(models, r.maps[i], assets, i);
    assets.preparingTerrain(maps);
    sprites = new ReplaySprites(client, assets);
  }

  public boolean getAsBoolean() {
    if (!assets.active()) return true;
    long now = clock.getAsLong();
    if (!assets.canLoad() || client.getRevision() != request.revision || now > deadline) {
      return finish();
    }
    if (now < next) return false;
    try {
      long slice = System.nanoTime() + SLICE_NANOS;
      if (!ready) {
        while (warmLook < request.looks.length) {
          if (!assets.canLoad()) return finish();
          if (models.player(request.looks[warmLook++]) == null && now < warmUntil) missing = true;
          if (System.nanoTime() >= slice) return false;
        }
        while (warmPose < request.poses.length) {
          if (!assets.canLoad()) return finish();
          CacheRequest.Pose p = request.poses[warmPose++];
          if (p.id >= ReplayScene.CROWD_MESH_START) {
            if (p.npc >= 0 && crowdNpcs.add(p.npc) && models.npc(p.npc) == null
                && now < warmUntil) missing = true;
          } else {
            Model base = p.look >= 0 ? models.player(request.looks[p.look], p) : models.npc(p.npc);
            if (base == null) {
              if (p.look >= 0) missingPlayer = true;
              if (now < warmUntil) missing = true;
            } else {
              if (p.look >= 0) playable = true;
              if (p.elapsed == p.confirmed && p.seq >= 0) models.warmPose(base, p);
            }
          }
          if (System.nanoTime() >= slice) return false;
        }
        boolean waitingForPlayer = missingPlayer && !playable;
        while (warmMap < maps.length) {
          if (!assets.canLoad()) return finish();
          long until = warmMap == 0 ? mapUntil : warmUntil;
          ReplayLand.Progress progress = maps[warmMap].prepare(slice, now < until, waitingForPlayer);
          if (progress == ReplayLand.Progress.YIELD) return false;
          if (progress == ReplayLand.Progress.WAIT) missing = true;
          warmMap++;
          if (System.nanoTime() >= slice) return false;
        }
        if (missing || waitingForPlayer) {
          warmMap = warmLook = warmPose = 0;
          missing = missingPlayer = false;
          crowdNpcs.clear();
          next = now + 150_000_000L;
          return false;
        }
        while (mapIndex < maps.length) {
          if (!assets.land(maps[mapIndex].terrain())) return false;
          mapIndex++;
          if (System.nanoTime() >= slice) return false;
        }
        ready = true;
        assets.terrainReady();
        spriteDeadline = Math.min(now + 3_000_000_000L, deadline - 500_000_000L);
        next = Math.min(now + 300_000_000L, spriteDeadline);
        return false;
      }
      while (hitsplatIndex < request.hitsplats.length) {
        if (!sprites.hitsplat(request.hitsplats[hitsplatIndex], now < spriteDeadline))
          return false;
        hitsplatIndex++;
        if (System.nanoTime() >= slice) return false;
      }
      while (overheadIndex < request.overhead_sprites.length) {
        int[] icon = request.overhead_sprites[overheadIndex];
        if (!sprites.overhead(icon[0], icon[1], now < spriteDeadline)) return false;
        overheadIndex++;
        if (System.nanoTime() >= slice) return false;
      }
      while (index < request.poses.length || effectIndex < request.effects.length || propIndex < request.props.length) {
        if (!assets.canLoad()) return finish();
        if (!modelQueue.advance() || System.nanoTime() >= slice) return false;
      }
      if (pileDeadline == 0) pileDeadline = now + 400_000_000L;
      while (pileIndex < loot.length) {
        if (!assets.canLoad()) return finish();
        ReplayLoot.Drop drop = request.loot.get(pileIndex);
        try {
          loot[pileIndex] = models.pile(assets, drop, now < pileDeadline);
        } catch (RuntimeException missingItem) {
          loot[pileIndex] = new ReplayLootView.Item(drop, null, drop.id);
        }
        if (loot[pileIndex] == null) return false;
        pileIndex++;
        if (System.nanoTime() >= slice) return false;
      }
      if (!loadLowerPlanes(slice)) return false;
    } catch (OutOfMemoryError exhausted) {
      assets.exhausted();
      return true;
    } catch (RuntimeException e) {
      org.slf4j.LoggerFactory.getLogger(AssetJob.class)
          .warn("Could not read local cache assets", e);
    }
    return finish();
  }

  private boolean loadLowerPlanes(long slice) {
    while (lowerMap < maps.length) {
      ReplayLand map = maps[lowerMap];
      if (lowerPlane >= map.request.lowerPlanes) {
        lowerMap++;
        lowerPlane = 0;
        continue;
      }
      if (!map.request.hasLowerPlane(lowerPlane)) {
        lowerPlane++;
        continue;
      }
      if (lower == null) {
        if (assets.hasPendingAssets()) return false;
        lower = map.lower(lowerPlane);
        if (!assets.reserveBackground(lower.cells, 0)) return true;
      }
      if (lowerDeadline == 0) lowerDeadline = clock.getAsLong() + 400_000_000L;
      boolean retry = clock.getAsLong() < lowerDeadline;
      ReplayLand.Progress progress = lower.prepareTiles(slice, retry);
      if (progress == ReplayLand.Progress.READY) {
        if (!assets.reserveBackground(lower.cells, lower.scenery.size())) lower.scenery.clear();
        progress = lower.prepareScenery(slice, retry);
      }
      if (progress == ReplayLand.Progress.YIELD) return false;
      if (progress == ReplayLand.Progress.WAIT) {
        next = clock.getAsLong() + 50_000_000L;
        return false;
      }
      if (!assets.land(lower.terrain())) return false;
      lowerPlane++;
      lower = null;
      if (System.nanoTime() >= slice) return false;
    }
    return true;
  }

  private boolean finish() {
    TextureProvider textures = client.getTextureProvider();
    return assets.ready(textures == null ? ReplayRaster.DEFAULT_BRIGHTNESS : textures.getBrightness(),
        java.util.Map.copyOf(models.npcOptions), loot);
  }

  private boolean sendPose() {
    if (index >= request.poses.length) return false;
    CacheRequest.Pose pose = request.poses[index];
    Model base = pose.look >= 0 ? models.player(request.looks[pose.look], pose) : models.npc(pose.npc);
    if (base != null && !models.sendMesh(assets, pose.id, models.pose(base, pose))) return false;
    index++;
    return true;
  }

  private boolean sendEffect() {
    if (effectIndex >= request.effects.length) return false;
    if (effectDeadline == 0) effectDeadline = clock.getAsLong() + 2_000_000_000L;
    if (!models.sendEffect(assets, request.effects[effectIndex], clock.getAsLong() < effectDeadline)) return false;
    effectIndex++;
    return true;
  }

  private boolean sendProp() {
    if (propIndex >= request.props.length) return false;
    if (propDeadline == 0) propDeadline = clock.getAsLong() + 2_000_000_000L;
    if (!models.sendProp(assets, request.props[propIndex], clock.getAsLong() < propDeadline)) return false;
    propIndex++;
    return true;
  }

  static final class ModelQueue {
    private final BooleanSupplier[] groups;
    private int next;

    ModelQueue(BooleanSupplier... groups) { this.groups = groups; }

    boolean advance() {
      for (int tried = 0; tried < groups.length; tried++) {
        BooleanSupplier group = groups[next];
        next = (next + 1) % groups.length;
        if (group.getAsBoolean()) return true;
      }
      return false;
    }
  }
}
