package se.sandr.killcam;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import se.sandr.killcam.PovTrack.Row;

final class PovProjectiles {
  static final int CYCLE = 20, RANGE = 24 * 128, MAX_ACTIVE = 96;
  static final int KEY = 0, EFFECT = 1, AGE = 2, LIFE = 3, X = 4, Y = 5, Z = 6, YAW = 7;

  private PovProjectiles() {}

  static List<ReplayFlightIndex.Event> paths(ReplayClip clip) {
    if (clip.pov == null || clip.frames.isEmpty() || clip.pov.total(PovTrack.PROJECTILE) == 0)
      return List.of();
    Map<Integer, ReplayFlightIndex.Event> paths = new LinkedHashMap<>();
    for (Row row : clip.pov.rows(PovTrack.PROJECTILE)) {
      if (row.t < clip.availableFrom || row.t > clip.duration || !PovSchema.projectile(row.v))
        continue;
      int scene = clip.sceneAt(row.t), key = row.v[KEY];
      var path = paths.get(key);
      if (path == null) {
        if (paths.size() >= ReplayCrowd.MAX_SHOTS) continue;
        paths.put(key, path = ReplayFlightIndex.Event.measured(scene, row));
      } else if (!path.invalid) path.append(scene, row);
      if (!clip.frames.get(clip.frameAt(row.t)).state.visible) path.invalid = true;
    }
    List<ReplayFlightIndex.Event> result = new ArrayList<>();
    for (var path : paths.values())
      if (!path.invalid && path.trace.size() > 1 && path.duration() > 0)
        result.add(path);
    return result;
  }

}
