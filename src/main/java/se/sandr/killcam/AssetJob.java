package se.sandr.killcam;

import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import net.runelite.api.Client;
import net.runelite.api.Model;
import net.runelite.api.TextureProvider;

/** Only the receiving client's game thread can request RuneLite cache assets and native poses. */
final class AssetJob implements BooleanSupplier {
  private final Client client;
  private final CacheRequest request;
  private final ReplayEngine.Assets assets;
  private final SceneModels models;
  private final ReplayLand[] maps;
  private final ReplaySprites sprites;
  private final long deadline = System.nanoTime() + 18_000_000_000L;
  private boolean ready;
  private int index, mapIndex;
  private int hitsplatIndex, overheadIndex, effectIndex, propIndex;
  private long next;
  private long spriteDeadline;
  private long effectDeadline, propDeadline;

  AssetJob(Client client, ReplayEngine.Assets assets, CacheRequest r) {
    this.client = client;
    this.assets = assets;
    request = r;
    models = new SceneModels(client);
    maps = new ReplayLand[r.maps.length];
    for (int i = 0; i < maps.length; i++) maps[i] = new ReplayLand(models, r.maps[i], assets, i);
    sprites = new ReplaySprites(client, assets);
  }

  public boolean getAsBoolean() {
    if (client.getRevision() != request.revision || System.nanoTime() > deadline) {
      return finish();
    }
    if (System.nanoTime() < next) return false;
    try {
      if (!ready) {
        boolean warm = true;
        for (ReplayLand map : maps) if (!map.prepare()) warm = false;
        for (CacheRequest.Look look : request.looks) if (models.player(look) == null) warm = false;
        Set<Integer> crowdNpcs = new HashSet<>();
        for (CacheRequest.Pose p : request.poses) {
          if (p.id >= ReplayScene.CROWD_MESH_START) {
            if (p.npc >= 0 && crowdNpcs.add(p.npc) && models.npc(p.npc) == null) warm = false;
            continue;
          }
          Model base = p.look >= 0 ? models.player(request.looks[p.look], p) : models.npc(p.npc);
          if (base == null) {
            warm = false;
            continue;
          }
          if (p.elapsed == p.confirmed && p.seq >= 0) models.pose(base, p);
        }
        if (!warm) {
          next = System.nanoTime() + 150_000_000L;
          return false;
        }
        while (mapIndex < maps.length) {
          if (!assets.land(maps[mapIndex].terrain())) return false;
          mapIndex++;
        }
        ready = true;
        spriteDeadline = System.nanoTime() + 3_000_000_000L;
        next = System.nanoTime() + 300_000_000L;
        return false;
      }
      long slice = System.nanoTime() + 4_000_000L;
      while (hitsplatIndex < request.hitsplats.length) {
        if (!sprites.hitsplat(request.hitsplats[hitsplatIndex], System.nanoTime() < spriteDeadline))
          return false;
        hitsplatIndex++;
        if (System.nanoTime() >= slice) return false;
      }
      while (overheadIndex < request.overhead_sprites.length) {
        int[] icon = request.overhead_sprites[overheadIndex];
        if (!sprites.overhead(icon[0], icon[1], System.nanoTime() < spriteDeadline)) return false;
        overheadIndex++;
        if (System.nanoTime() >= slice) return false;
      }
      while (propIndex < request.props.length) {
        if (propDeadline == 0) propDeadline = System.nanoTime() + 2_000_000_000L;
        if (!models.sendProp(assets, request.props[propIndex], System.nanoTime() < propDeadline)) return false;
        propIndex++;
        if (System.nanoTime() >= slice) return false;
      }
      while (index < request.poses.length) {
        CacheRequest.Pose p = request.poses[index];
        Model base = p.look >= 0 ? models.player(request.looks[p.look], p) : models.npc(p.npc);
        if (!models.sendMesh(assets, p.id, models.pose(base, p))) return false;
        index++;
        if (System.nanoTime() >= slice) return false;
      }
      while (effectIndex < request.effects.length) {
        if (effectDeadline == 0) effectDeadline = System.nanoTime() + 2_000_000_000L;
        CacheRequest.Effect effect = request.effects[effectIndex];
        if (!models.sendEffect(assets, effect, System.nanoTime() < effectDeadline)) return false;
        effectIndex++;
        if (System.nanoTime() >= slice) return false;
      }
    } catch (RuntimeException e) {
      org.slf4j.LoggerFactory.getLogger(AssetJob.class)
          .warn("Could not read local cache assets", e);
    }
    return finish();
  }

  private boolean finish() {
    TextureProvider textures = client.getTextureProvider();
    return assets.ready(textures == null ? ReplayRaster.DEFAULT_BRIGHTNESS : textures.getBrightness());
  }
}
