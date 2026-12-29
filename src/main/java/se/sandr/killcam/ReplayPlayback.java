package se.sandr.killcam;

import static java.lang.Math.*;
import static se.sandr.killcam.ReplayRaster.clamp;
import se.sandr.killcam.KillCamConfig.ReplayStyle;

final class ReplayPlayback {
  static final int REAL_VIEW=1, REPLAY_3D=2, PK_CAM=3, DEATH_CAM=4, SPLIT_SCREEN=5;
  static final class Camera {
    float yaw, pitch, distance, x, y;

    Camera(float yaw, float pitch, float distance) {
      this.yaw = yaw;
      this.pitch = pitch;
      this.distance = distance;
    }
  }

  int start, duration;
  private static final int FINAL_FRAME_MS = 200;
  final int closeDelay;
  boolean playing = true, finished;
  Camera camera;
  private Camera saved3d;
  private final boolean hasRealView;
  private ReplayStyle style = ReplayStyle.BOTH;
  int speed = 2;
  private long anchor;
  private int halfMillis;

  ReplayPlayback(ReplayClip clip, long now) {
    duration = clip.availableUntil();
    hasRealView = clip.hasRealView();
    start = clip.availableFrom;
    halfMillis = start * 2;
    closeDelay = clip.test ? 3000 : FINAL_FRAME_MS;
    anchor = now;
  }

  private int halfTime(long now) {
    return (int) min(duration * 2, halfMillis + (playing ? max(0, now - anchor) * speed : 0));
  }

  int time(long now) { return halfTime(now) / 2; }

  void advance(long now) {
    if (playing && time(now) == duration) {
      halfMillis = duration * 2;
      anchor = now;
      playing = false;
      finished = true;
    }
  }

  void finalFrameRendered(long now) { anchor = now; }

  boolean expired(long now, boolean queued) {
    return finished && now - anchor >= (queued ? FINAL_FRAME_MS : closeDelay);
  }

  void switchRecording(ReplayClip clip, long now) {
    switchRecording(clip.availableFrom, clip.availableUntil(), now);
  }

  void range(int from, int until, long now) {
    int previous = halfTime(now);
    boolean atEnd = previous == duration * 2;
    start = from;
    duration = until;
    if (previous < start * 2 || previous > duration * 2 || atEnd && playing) {
      halfMillis = max(start * 2, min(duration * 2, previous));
      anchor = now;
    }
    if (finished && previous < duration * 2) finished = false;
  }

  void switchRecording(int from, int until, long now) {
    range(from, until, now);
    camera = saved3d = null;
    if (style == ReplayStyle.REPLAY_3D_ONLY) selectView(REPLAY_3D, null, 0);
  }

  boolean applyStyle(ReplayStyle next) {
    if (!hasRealView || style == next) return false;
    style = next;
    if (style == ReplayStyle.REAL_VIEW_ONLY) selectView(REAL_VIEW, null, 0);
    if (style == ReplayStyle.REPLAY_3D_ONLY) selectView(REPLAY_3D, null, 0);
    return true;
  }

  private boolean selectView(int view, ReplayScene scene, int time) {
    if (view == 0) view = camera == null ? REPLAY_3D : REAL_VIEW;
    if (view == REAL_VIEW && camera != null) {
      saved3d = camera;
      camera = null;
      return true;
    }
    if (view != REPLAY_3D || camera != null) return false;
    if (scene != null) {
      Camera recorded = PovProjection.manual(scene.clip, max(start, min(duration, time)));
      if (recorded != null) saved3d = recorded;
    }
    if (saved3d == null) {
      var standard = ReplayClip.standardCamera();
      saved3d = new Camera(standard[0], standard[1], standard[2]);
    }
    camera = saved3d;
    return true;
  }

  boolean control(char op, int a, int b, ReplayScene scene, long now) {
    if (op == 'v') return hasRealView && style == ReplayStyle.BOTH
        && selectView(a, a == REPLAY_3D ? scene : null, b);
    if (hasRealView && camera == null && (op == 'r' || op == 'o' || op == 'z' || op == 'm')) return false;
    if (op == 'p' || op == 't' || op == 'd' || op == 's' && playing) {
      halfMillis = halfTime(now);
      anchor = now;
      finished = false;
    }
    switch (op) {
      case 'p':
        if (halfMillis == duration * 2) {
          halfMillis = start * 2;
          playing = true;
        } else playing = !playing;
        break;
      case 't':
      case 'd':
        halfMillis = 2 * max(start, min(duration, op == 't' ? a : halfMillis / 2 + a));
        playing = false;
        break;
      case 's':
        speed = speed == 2 ? 1 : speed == 1 ? 4 : 2;
        break;
      case 'r':
        camera = saved3d = null;
        if (hasRealView) selectView(REPLAY_3D, null, 0);
        break;
      case 'o':
      case 'z':
      case 'm':
        if (camera == null) camera = scene.camera(time(now));
        moveCamera(op, a, b);
        break;
    }
    return true;
  }

  private void moveCamera(char op, int a, int b) {
    if (op == 'o') {
      float yaw = camera.yaw - a * 3f;
      camera.yaw = yaw - 2048 * (float) floor(yaw / 2048);
      camera.pitch = clamp(camera.pitch + b * 2f, 60, 490);
    } else if (op == 'z') {
      camera.distance = clamp(camera.distance * (float) pow(1.14, clamp(a, -12, 12)), 360, 5400);
    } else {
      float angle = camera.yaw * ReplayRaster.ANGLE, sin = (float) sin(angle), cos = (float) cos(angle);
      float scale = camera.distance / (ReplayRaster.FOCAL * 128), right = -a * scale;
      float away = b * scale / max(.25f, (float) sin(camera.pitch * ReplayRaster.ANGLE));
      camera.x = clamp(camera.x + right * cos - away * sin, -10, 10);
      camera.y = clamp(camera.y + right * sin + away * cos, -10, 10);
    }
  }
}
