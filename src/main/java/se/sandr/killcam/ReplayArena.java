package se.sandr.killcam;

import java.util.List;
import lombok.*;
import net.runelite.api.gameval.*;

final class ReplayArena {
  static final int MAX_FLOORS = 256, MAX_TORNADOES = 8, MAX_IMPACTS = 128, MAX_PROPS = 128;
  static final int LEGACY_IMPACTS = 16;
  final ReplayClip.Track<Frame> frames = new ReplayClip.Track<>(f -> f.time);

  boolean extended() { return frames.stream().anyMatch(f -> f.snapshot.impacts.size() > LEGACY_IMPACTS); }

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
  }

  @AllArgsConstructor
  @EqualsAndHashCode
  static final class Prop {
    final PropKey key;
    final int model, x, y, height, yaw, sequence, frame;

    static Prop absent(PropKey key) { return new Prop(key, -1, 0, 0, 0, 0, -1, 0); }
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
    var last = frames.last();
    if (last != null && last.time == time || !snapshot.equals(last == null ? Snapshot.EMPTY : last.snapshot))
      frames.update(new Frame(time, snapshot));
  }

  int frameAt(int time) { return frames.at(time); }
}
