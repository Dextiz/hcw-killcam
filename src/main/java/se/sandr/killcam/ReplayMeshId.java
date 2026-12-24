package se.sandr.killcam;

/** Shared scene mesh map, including smoothing poses; keys never serialized. Negative = projectiles. First block: primary poses and <=8 terrains. */
enum ReplayMeshId {
  CROWD, FLOOR, OBJECT, KEYFRAME, LOOT, TORNADO, IMPACT, SPOT;

  private static final int BLOCK = 1 << 20;

  int key(int index) {
    if (index < 0 || index >= BLOCK) throw new IllegalArgumentException("Invalid mesh index");
    return (ordinal() + 1) * BLOCK + index;
  }
}
