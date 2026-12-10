package se.sandr.killcam;

import java.util.ArrayList;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.ObjectID;

/** Changes to the arena that cannot be reconstructed from the static map. */
final class ReplayArena {
  static final int MAX_FLOORS = 256, MAX_TORNADOES = 8, MAX_IMPACTS = 16, MAX_PROPS = 128;
  final List<Frame> frames = new ArrayList<>();

  static boolean dangerFloor(int id) {
    return id == ObjectID.PRIF_GAUNTLET_FLOOR_TILE_01_WARNING
        || id == ObjectID.PRIF_GAUNTLET_FLOOR_TILE_01_WARNING_HM
        || id == ObjectID.PRIF_GAUNTLET_FLOOR_TILE_01_HIT
        || id == ObjectID.PRIF_GAUNTLET_FLOOR_TILE_01_HIT_HM;
  }

  static boolean gauntletFloor(int id) {
    return dangerFloor(id) || id == ObjectID.PRIF_GAUNTLET_FLOOR_TILE_01
        || id == ObjectID.PRIF_GAUNTLET_FLOOR_TILE_01_HM;
  }

  static boolean tornado(int id) {
    return id == NpcID.CRYSTAL_HUNLLEF_CRYSTALS || id == NpcID.CRYSTAL_HUNLLEF_CRYSTALS_HM;
  }

  @AllArgsConstructor
  @EqualsAndHashCode
  static final class Floor {
    final int x, y, id, type, yaw;
  }

  @AllArgsConstructor
  @EqualsAndHashCode
  static final class Tornado {
    final int index, id, x, y, yaw, sequence, frame;
  }

  @AllArgsConstructor
  @EqualsAndHashCode
  static final class Impact {
    final int id, x, y, height, frame;
  }

  @AllArgsConstructor
  @EqualsAndHashCode
  static final class PropKey {
    final int x, y, id, type;

    int tile() { return x << 14 | y; }

    boolean wallDecoration() {
      if (type >= 4 && type <= 8) return true;
      // The Gauntlet places these symbols as type-10 objects on the wall's tile.
      switch (id) {
        case ObjectID.PRIF_GAUNTLET_WALL_ARCH_RED_LIT_HM:
        case ObjectID.PRIF_GAUNTLET_WALL_ARCH_RED_LIT_INACTIVE_HM:
        case ObjectID.PRIF_GAUNTLET_WALL_ARCH_RED_UNLIT_HM:
        case ObjectID.PRIF_GAUNTLET_WALL_ARCH_BLUE_LIT:
        case ObjectID.PRIF_GAUNTLET_WALL_ARCH_BLUE_LIT_INACTIVE:
        case ObjectID.PRIF_GAUNTLET_WALL_ARCH_BLUE_UNLIT:
          return true;
        default:
          return false;
      }
    }
  }

  @AllArgsConstructor
  @EqualsAndHashCode
  static final class Prop {
    final PropKey key;
    final int model, x, y, height, yaw, sequence, frame;

    static Prop absent(PropKey key) {
      return new Prop(key, -1, 0, 0, 0, 0, -1, 0);
    }
  }

  @AllArgsConstructor
  @EqualsAndHashCode
  static final class Snapshot {
    static final Snapshot EMPTY = new Snapshot(List.of(), List.of(), List.of());
    final List<Floor> floor;
    final List<Tornado> tornadoes;
    final List<Impact> impacts;
    final List<Prop> props;

    Snapshot(List<Floor> floor, List<Tornado> tornadoes, List<Impact> impacts) {
      this(floor, tornadoes, impacts, List.of());
    }
  }

  @AllArgsConstructor
  static final class Frame {
    final int time;
    final Snapshot snapshot;
  }

  void observe(int time, Snapshot snapshot) {
    int last = frames.size() - 1;
    if (last >= 0 && frames.get(last).time == time) {
      frames.set(last, new Frame(time, snapshot));
    } else if (!snapshot.equals(last < 0 ? Snapshot.EMPTY : frames.get(last).snapshot)) {
      frames.add(new Frame(time, snapshot));
    }
  }

  int frameAt(int time) {
    int lo = 0, hi = frames.size();
    while (lo < hi) {
      int mid = (lo + hi) / 2;
      if (frames.get(mid).time <= time) lo = mid + 1;
      else hi = mid;
    }
    return lo - 1;
  }
}
