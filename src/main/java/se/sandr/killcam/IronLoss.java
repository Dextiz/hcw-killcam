package se.sandr.killcam;

import java.util.Locale;
import net.runelite.api.vars.AccountType;

/** Binds a loss to the local player, never to a change in a teammate's life counter alone. */
final class IronLoss {
  private String owner;
  private int world, kind, before;
  private long lastHard = -1, marker = -1, personal = -1, changed = -1;
  private boolean downgrade;
  void reset() {
    owner = null;
    kind = 0;
    lastHard = marker = personal = changed = -1;
    downgrade = false;
  }

  void update(String name, int world, AccountType type, int lost, long now) {
    if (name == null || name.isBlank()) return;
    if (!name.equals(owner) || this.world != world) {
      reset();
      owner = name;
      this.world = world;
    }
    if (marker >= 0 && now-marker > ReplayRecorder.CONFIRM_WINDOW) resetEvent();
    int current = type == AccountType.HARDCORE_IRONMAN ? ReplayDetails.HCIM
        : type == AccountType.HARDCORE_GROUP_IRONMAN ? ReplayDetails.HCGIM : 0;
    if (kind == ReplayDetails.HCGIM && lost > before && current != ReplayDetails.HCIM) {
      changed = now;
      before = lost;
    }
    if (current != 0) {
      if (marker < 0) downgrade = false;
      if (kind != current) resetEvent();
      kind = current;
      lastHard = now;
      before = lost;
    } else if (kind == ReplayDetails.HCIM && type == AccountType.IRONMAN
        || kind == ReplayDetails.HCGIM && type == AccountType.GROUP_IRONMAN) {
      downgrade = true;
    }
  }

  int source(String name, int world, long now) {
    return owner != null && owner.equals(name) && this.world == world && lastHard >= 0
        && (now-lastHard <= 3000 || marker >= 0 && now-marker <= ReplayClip.AFTER) ? kind : 0;
  }

  boolean marked() { return marker >= 0; }

  void marked(long now) { if (marker < 0) marker = now; }

  void message(String line, long now) {
    if (kind != ReplayDetails.HCGIM || owner == null) return;
    String msg = line.toLowerCase(Locale.ROOT);
    String player = owner.toLowerCase(Locale.ROOT).replace('\u00a0',' ');
    if ((msg.startsWith("you have lost ") || msg.startsWith("your death ") || msg.startsWith(player+" has lost "))
        && msg.contains("life") && (msg.contains("group") || msg.contains("hardcore"))) personal = now;
  }

  long ready(long now) {
    if (marker < 0 || now-marker > ReplayRecorder.CONFIRM_WINDOW) return -1;
    if (kind == ReplayDetails.HCIM && downgrade) return marker;
    if (kind == ReplayDetails.HCGIM && personal >= 0 && personal >= marker-2000
        && (downgrade || changed >= 0 && changed >= marker-2000)) return marker;
    return -1;
  }

  void confirmed() { resetEvent(); }
  private void resetEvent() { marker = changed = personal = -1; downgrade = false; }
}
