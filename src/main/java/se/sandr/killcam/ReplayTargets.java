package se.sandr.killcam;

import java.util.Arrays;
import java.util.Map;

final class ReplayTargets {
  private static final int CAP = ReplayCrowd.ACTOR_LIMIT + 6;
  final byte[] pixels;
  int width=ReplayWindow.WIDTH, height=ReplayWindow.HEIGHT;
  int composedWidth, composedHeight;
  boolean fixedWorld;
  int fixedBottom = ReplayResolution.FIXED_H;
  ReplayTargets(){this(ReplayWindow.WIDTH*ReplayWindow.HEIGHT);}
  ReplayTargets(int capacity){pixels=new byte[capacity];}
  private final int[] tileX = new int[CAP], tileY = new int[CAP], models = new int[CAP];
  private final int[] combatLevels = new int[CAP];
  private final String[] names = new String[CAP];
  final ReplayLootView loot = new ReplayLootView();
  PovMinimap minimap;
  PovLegacyMenu recordedMenu;
  private int size;
  Map<Integer, ReplayMenu.Npc> npcs = Map.of();
  byte current;
  boolean hasActors() { return size != 0; }

  void repeat() {
    if(minimap!=null)minimap.repeat();
    size = current = 0;
    loot.clear();
  }

  void clear() {
    recordedMenu = null;
    if(minimap!=null)minimap.clear();
    Arrays.fill(pixels,0,width*height,(byte)0);
    npcs = Map.of();
    Arrays.fill(names, null);
    repeat();
  }

  void actor(int model, String label, float x, float y) {
    actor(model, label, x, y, 0);
  }

  void actor(int model, String label, float x, float y, int combatLevel) {
    actor(model, label, x, y, combatLevel, -1);
  }

  void actor(int model, String label, float x, float y, int combatLevel, int key) {
    current = 0;
    if (size + 1 >= CAP) return;
    current = (byte) ++size;
    if(minimap!=null)minimap.actor(x,y,model<0,key);
    models[size] = model;
    combatLevels[size] = combatLevel;
    ReplayMenu.Npc info = model >= 0 && label == null ? npcs.get(model) : null;
    names[size] = info == null ? label : info.name;
    tileX[size] = (int) Math.floor(x);
    tileY[size] = (int) Math.floor(y);
  }

  static String member(ReplayClip clip, int key) {
    if (!clip.publicTrack && !clip.fromRelay)
      return clip.names.get(key);
    if (clip.publicTrack && clip.sharedNames.get(key) != null) return clip.sharedNames.get(key);
    if (!clip.publicTrack || key != 0) return null;
    return clip.pkVictim != null ? clip.pkVictim : clip.broadcastOpponent;
  }

  private int[] hit(int x, int y, int width, int height) {
    if (x < 0 || y < 0 || x >= width || y >= height) return null;
    int sx = ReplayWindow.toNative(x,width,this.width);
    int sy = ReplayWindow.toNative(y,height,this.height);
    int id = pixels[sy * this.width + sx] & 255;
    if (id == 0 || id > size) return null;
    int[] actors = new int[size];
    int count = 0;
    actors[count++] = id;
    for (int i = 1; i <= size; i++) {
      if (i != id && tileX[i] == tileX[id] && tileY[i] == tileY[id]) actors[count++] = i;
    }
    return Arrays.copyOf(actors, count);
  }

  ReplayMenu menu(int x, int y, int width, int height, String player, int combat, ReplayMenuFont font) {
    return menuAt(x,y,width,height,x,y,player,combat,font);
  }

  ReplayMenu menuAt(int x, int y, int width, int height, int labelX, int labelY,
      String player, int combat, ReplayMenuFont font) {
    int[] actors = hit(x, y, width, height);
    ReplayMenu menu = new ReplayMenu(combat, font);
    int tile = -1;
    if (actors != null) for (int id : actors) {
      if (tileX[id] >= 0 && tileX[id] < ReplayLoot.SIDE && tileY[id] >= 0 && tileY[id] < ReplayLoot.SIDE)
        tile = tileX[id] * ReplayLoot.SIDE + tileY[id];
      int model = models[id];
      ReplayMenu.Npc info = model < 0 ? null : npcs.get(model);
      boolean self = model < 0 && player != null && names[id] != null
          && player.equals(names[id].replace('\u00a0', ' ').strip());
      int level = self ? combat : model < 0 ? combatLevels[id] : info == null ? 0 : info.level;
      menu.add(model, names[id], level);
    }
    loot.examine(menu, labelX, labelY, tile);
    return menu.rows.isEmpty() ? null : menu;
  }

  String[] pick(int x, int y, int width, int height) {
    int[] actors = hit(x, y, width, height);
    if (actors == null) return null;
    String[] lines = new String[actors.length];
    for (int i = 0; i < actors.length; i++) lines[i] = line(actors[i]);
    return lines;
  }

  private String line(int id) {
    int model = models[id];
    String name = names[id];
    if (model < 0) return name == null ? "Player · name unavailable" : "Player · " + name;
    return name == null ? "NPC #" + model : "NPC · " + name;
  }
}
