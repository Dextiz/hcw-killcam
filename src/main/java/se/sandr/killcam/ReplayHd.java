package se.sandr.killcam;

import static java.lang.Math.*;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import java.io.*;
import java.util.*;
import javax.imageio.ImageIO;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.util.ImageUtil;
import se.sandr.killcam.ReplayRaster.Pattern;
import se.sandr.killcam.ReplayScene.World;
import java.util.function.Function;

final class ReplayHd {
  private static final String SCENE = "/rs117/hd/scene/";
  final float dx, dy;
  final int sky;
  final int[] colors = new int[17*768];

  private static final class Entry {
    String name, area, condition, replacementCondition, groundMaterial, parent, flowMap;
    float[] flowMapDuration;
    float flowMapStrength;
    String[] areas, materialsToReplace, materials;
    int[][] aabbs, regionBoxes;
    int[] regions, overlayIds, underlayIds;
    int vanillaTextureIndex = -1;
    boolean unlit;
    float[] scrollSpeed, shadowAngles = {52,235};
    JsonElement ambientColor, directionalColor, fogColor;
    float ambientStrength = 1, directionalStrength = .25f;

    boolean covers(int[] p, Set<String> matches) {
      int x = p[0], y = p[1], z = p[2];
      if (aabbs != null) for (int[] b : aabbs) {
        int n = b.length;
        if (n <= 3 ? x == b[0] && y == b[1] && (n == 2 || z == b[2])
            : between(x,b[0],b[n == 6 ? 3 : 2]) && between(y,b[1],b[n == 6 ? 4 : 3])
            && (n == 4 || (n == 5 ? z == b[4] : between(z,b[2],b[5])))) return true;
      }
      x >>= 6; y >>= 6;
      if (regions != null) for (int r : regions) if (r == x*256+y) return true;
      if (regionBoxes != null) for (int[] b : regionBoxes)
        if (between(x,b[0] >> 8,b[1] >> 8) && between(y,b[0]&255,b[1]&255)) return true;
      if (areas != null) for (String a : areas) if (matches.contains(a)) return true;
      return false;
    }

    private static boolean between(int v, int a, int b) { return min(a,b) <= v && v <= max(a,b); }
  }

  private static Entry[] read(Gson gson, Class<?> plugin, String name) throws IOException {
    try (var in = plugin.getResourceAsStream(SCENE + name + ".json")) {
      if (in == null) throw new IOException();
      return gson.fromJson(new InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8), Entry[].class);
    }
  }

  static void prepare(PluginManager manager, ConfigManager config, Gson gson, World w, long budget) {
    if (manager == null || w.bytes + 53000 > budget) return;
    try {
      for (var p : manager.getPlugins()) {
        if (!p.getClass().getName().equals("rs117.hd.HdPlugin") || !manager.isPluginActive(p)) continue;
        load(gson, p.getClass(), k -> config.getConfiguration("hd", k), w, budget);
        w.enabled = () -> manager.isPluginActive(p);
        return;
      }
    } catch (IOException | RuntimeException unavailable) {
      w.enabled = null;
    }
  }

  static void load(Gson gson, Class<?> plugin, Function<String,String> config, World w, long budget) throws IOException {
    budget = min(budget, w.bytes + (2L << 20));
    Entry[] areas = read(gson, plugin, "areas"), lights = read(gson, plugin, "environments");
    Entry[] materials = read(gson, plugin, "materials");
    materials(plugin, config, w, budget - 53000L*w.ground.length, materials);
    boolean ground = !"false".equals(config.apply("groundTextures"));
    Map<String, String> terrain = new HashMap<>();
    Map<String, Pattern> images = new HashMap<>();
    Entry[] tiles = {};
    if (ground) {
      Map<String,String> sources = new HashMap<>();
      for (Entry e : materials)
        sources.put(e.name, e.parent == null ? e.name : sources.getOrDefault(e.parent, e.parent));
      for (Entry e : read(gson, plugin, "ground_materials")) if (e.materials != null && e.materials.length > 0)
        terrain.put(e.name, sources.getOrDefault(e.materials[0], e.materials[0]));
      tiles = read(gson, plugin, "tile_overrides");
    }
    for (var land : w.ground) {
      if (land.center == null || w.bytes + 53000 > budget) continue;
      Set<String> matches = new HashSet<>();
      for (Entry a : areas) if (a.covers(land.center, matches)) matches.add(a.name);
      Entry env = new Entry();
      for (Entry e : lights) if (e.condition == null && matches.contains(e.area)) { env = e; break; }
      land.light = new ReplayHd(env, land.center[3]);
      w.bytes += 53000;
      matches.add("ALL");
      for (Entry tile : tiles) {
        String file = terrain.get(tile.groundMaterial);
        if (file == null || !matches.contains(tile.area) || tile.condition != null) continue;
        for (int sign : new int[]{1,-1}) {
          int[] ids = sign > 0 ? tile.underlayIds : tile.overlayIds;
          if (ids == null) continue;
          for (int id : ids) {
            Pattern p = land.surfaces.get(id*sign);
            if (p == null || p.hd != null) continue;
            if (!images.containsKey(file)) {
              int[] data = image(plugin, file, w, budget);
              if (data != null) p.replace(data, false, null);
              images.put(file, p.hd);
            }
            p.hd = images.get(file);
          }
        }
      }
    }
  }

  private static void materials(Class<?> plugin, Function<String,String> config, World w,
                                long budget, Entry[] materials) {
    String mode = config.apply("shadowMode");
    int side = "FAST".equals(mode) ? 256 : 512;
    if (!"OFF".equals(mode) && w.bytes + side*side*4L + 1024 <= budget) {
      w.shadow = new ReplayRaster(side);
      w.bytes += side*side*4L + 1024;
    }
    String cape = config.apply("infernalCape");
    boolean models = !"false".equals(config.apply("objectTextures"));
    Map<String,Pattern> flows = new HashMap<>();
    Map<String,Integer> ids = new HashMap<>();
    for (Entry e : materials) {
      if (e.vanillaTextureIndex >= 0) {
        ids.put(e.name, e.vanillaTextureIndex);
        Pattern base = w.textures.get(e.vanillaTextureIndex);
        if (base == null) continue;
        base.unlit = e.unlit;
        if (e.flowMap != null && e.flowMapDuration != null && e.flowMapDuration.length == 2) {
          base.flow = flows.computeIfAbsent(e.flowMap, name -> {
            int[] pixels = image(plugin, name, w, budget);
            if (pixels == null) return null;
            Pattern p = new Pattern(0);
            p.load(pixels, 0, 0);
            return p;
          });
          base.flowU = .001f/max(.1f, e.flowMapDuration[0]);
          base.flowV = .001f/max(.1f, e.flowMapDuration[1]);
          base.strength = e.flowMapStrength/255;
        }
      }
      if (e.materialsToReplace == null) continue;
      String when = e.replacementCondition;
      if (!("modelTextures".equals(when) && models
          || "hdInfernalCape".equals(when) && (cape == null || cape.equals("HD"))
          || "legacyInfernalCape".equals(when) && "LEGACY".equals(cape))) continue;
      for (String name : e.materialsToReplace) {
        var base = w.textures.get(ids.get(name));
        if (base == null) continue;
        int[] data = image(plugin, e.name, w, budget);
        if (data != null) base.replace(data, e.unlit, e.scrollSpeed);
      }
    }
  }

  private static int[] image(Class<?> plugin, String name, World w, long budget) {
    if (w.bytes + 88000 > budget || !name.matches("[A-Z0-9_]+")) return null;
    for (String ext : List.of(".png",".jpg")) {
      try (var in = plugin.getResourceAsStream(SCENE + "textures/" + name.toLowerCase(Locale.ROOT) + ext)) {
        if (in == null) continue;
        var image = ImageUtil.resizeImage(ImageIO.read(in), 128, 128);
        var pixels = image.getRGB(0,0,128,128,null,0,128);
        for (int i = 0; i < pixels.length; i++)
          pixels[i] = pixels[i] >>> 24 < 128 ? 0 : max(1, pixels[i] & 0xffffff);
        w.bytes += 88000;
        return pixels;
      } catch (IOException | RuntimeException missing) {}
    }
    return null;
  }

  private static double channel(JsonElement c, int i) {
    return c == null ? 1 : pow((c.isJsonArray() ? c.getAsJsonArray().get(2-i).getAsDouble()
        : Integer.decode(c.getAsString()) >> (8*i) & 255) / 255, 2.2);
  }

  private ReplayHd(Entry e, int rotation) {
    sky = e.fogColor != null && e.fogColor.isJsonPrimitive() ? Integer.decode(e.fogColor.getAsString()) : 0x242b2a;
    double contrast = e.fogColor == null ? 0 : max(0, 1 - max(sky >> 16 & 255, max(sky >> 8 & 255, sky & 255)) / 128.0);
    double tilt = tan(toRadians(max(8, e.shadowAngles[0])));
    double az = toRadians(e.shadowAngles[1] + 90 * rotation);
    dx = (float) (-sin(az) / tilt);
    dy = (float) (-cos(az) / tilt);
    for (int i = 0; i < 3; i++) for (int k = 0; k <= 16; k++) {
      double light = channel(e.ambientColor,i)*e.ambientStrength
          + channel(e.directionalColor,i)*e.directionalStrength*k*.035;
      double gain = pow(max(.07, light / 1.5), 1/2.2);
      for (int j = 0; j < 256; j++) {
        double x = j / 255.0, tone = x + contrast*x*(1-x)*(2*x-1);
        colors[k*768+i*256+j] = (int) min(255, round(tone*255*gain)) << (8*i);
      }
    }
  }

  int shade(int rgb, int sun) {
    int i = sun*768;
    return colors[i+(rgb&255)] | colors[i+256+(rgb>>8&255)] | colors[i+512+(rgb>>16&255)];
  }
}
