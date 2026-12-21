package se.sandr.killcam;

/**
 * All mesh producers in a scene share one map, including the poses added for smoothing.
 * These keys are local to playback and never serialized. Negative keys are projectiles.
 * The first block holds primary poses and up to eight terrain maps.
 */
enum ReplayMeshId {
  CROWD, FLOOR, OBJECT, KEYFRAME, LOOT, TORNADO, IMPACT, SPOT;

  private static final int BLOCK = 1 << 20;

  int key(int index) {
    if (index < 0 || index >= BLOCK) throw new IllegalArgumentException("Invalid mesh index");
    return (ordinal() + 1) * BLOCK + index;
  }
}
