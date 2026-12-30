package se.sandr.killcam;

import static net.runelite.api.vars.AccountType.*;
import static se.sandr.killcam.ReplayDetails.*;

import java.util.Locale;
import net.runelite.api.vars.AccountType;

final class IronLoss extends DeathLife {
  private int kind, before;
  private long lastHard = -1, personal = -1, changed = -1;
  private boolean downgrade, recorded, respawned;
  @Override void reset() {
    owner = null;
    recorded = respawned = false;
    kind = 0;
    lastHard = -1;
    resetEvent();
  }

  void update(String name, int world, AccountType type, int lost, long now) {
    if (name == null || name.isBlank()) return;
    if (!matches(name, world)) begin(name, world);
    if (expired(now)) resetEvent();
    int current = type == HARDCORE_IRONMAN ? HCIM
        : type == HARDCORE_GROUP_IRONMAN ? HCGIM : 0;
    if (kind == HCGIM && lost > before && current != HCIM) {
      changed = now;
      before = lost;
    }
    if (current != 0) {
      if (marker < 0) downgrade = false;
      if (kind != current) resetEvent();
      kind = current;
      lastHard = now;
      before = lost;
    } else if (kind == HCIM && type == IRONMAN
        || kind == HCGIM && type == GROUP_IRONMAN) {
      downgrade = true;
    }
  }

  int source(String name, int world, long now) {
    return matches(name, world) && lastHard >= 0
        && (now-lastHard <= 3000 || marker >= 0 && now-marker <= ReplayClip.AFTER) ? kind : 0;
  }

  boolean marked() { return marker >= 0; }

  void alive() { respawned = recorded; }

  boolean canCapture(String name, int world, boolean dead) {
    return !matches(name, world) || !recorded || respawned && dead;
  }

  void captured(String name, int world, long now, boolean hardcore) {
    if (!matches(name, world)) begin(name, world);
    recorded = true;
    respawned = false;
    if (marked()) clearMarker();
    if (hardcore) marked(now);
  }

  void message(String line, long now) {
    if (kind != HCGIM || owner == null) return;
    String msg = line.toLowerCase(Locale.ROOT);
    String player = owner.toLowerCase(Locale.ROOT).replace('\u00a0',' ');
    if ((msg.startsWith("you have lost ") || msg.startsWith("your death ") || msg.startsWith(player+" has lost "))
        && msg.contains("life") && (msg.contains("group") || msg.contains("hardcore"))) personal = now;
  }

  @Override boolean evidence(long now) {
    long earliest = Math.max(0, marker - 2000);
    return kind == HCIM && downgrade
        || kind == HCGIM && personal >= earliest && (downgrade || changed >= earliest);
  }

  @Override void confirmed() {
    if (downgrade) kind = 0;
    resetEvent();
  }
  private void resetEvent() {
    changed = personal = -1;
    downgrade = false;
    clearMarker();
  }
}
