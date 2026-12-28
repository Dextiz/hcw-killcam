package se.sandr.killcam;

import static se.sandr.killcam.ReplayMotion.clamp;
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
    return (int) Math.min(duration * 2, halfMillis + (playing ? Math.max(0, now - anchor) * speed : 0));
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

  boolean expired(long now) { return expired(now, false); }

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
      halfMillis = Math.max(start * 2, Math.min(duration * 2, previous));
      anchor = now;
    }
    if (finished && previous < duration * 2) finished = false;
  }

  void switchRecording(int from, int until, long now) {
    range(from, until, now);
    camera = saved3d = null;
    if (style == ReplayStyle.REPLAY_3D_ONLY) selectView(REPLAY_3D);
  }

  boolean applyStyle(ReplayStyle next) {
    if (!hasRealView || style == next) return false;
    style = next;
    if (style == ReplayStyle.REAL_VIEW_ONLY) selectView(REAL_VIEW);
    if (style == ReplayStyle.REPLAY_3D_ONLY) selectView(REPLAY_3D);
    return true;
  }

  private void selectView(int view) {
    if (view == REAL_VIEW || view == 0 && camera != null) {
      if (camera != null) saved3d = camera;
      camera = null;
    } else if (camera == null && (view == REPLAY_3D || view == 0)) {
      if (saved3d == null) {
        int[] standard = ReplayClip.standardCamera();
        saved3d = new Camera(standard[0], standard[1], standard[2]);
      }
      camera = saved3d;
    }
  }

  boolean control(char op, int a, int b, ReplayScene scene, long now) {
    if (op == 'v') {
      if (!hasRealView || style != ReplayStyle.BOTH) return false;
      boolean wasReal = camera == null;
      selectView(a);
      if (wasReal && camera != null && a == REPLAY_3D) {
        Camera recorded = PovProjection.manual(scene.clip, Math.max(start, Math.min(duration, b)));
        if (recorded != null) camera = saved3d = recorded;
      }
      return wasReal != (camera == null);
    }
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
        halfMillis = 2 * Math.max(start, Math.min(duration, op == 't' ? a : halfMillis / 2 + a));
        playing = false;
        break;
      case 's':
        speed = speed == 2 ? 1 : speed == 1 ? 4 : 2;
        break;
      case 'r':
        camera = null;
        saved3d = null;
        if (hasRealView) selectView(REPLAY_3D);
        break;
      case 'o':
      case 'z':
      case 'm':
        if (camera == null) camera = scene.camera(time(now));
        moveCamera(op, a, b);
        break;
      default:
        break;
    }
    return true;
  }

  private void moveCamera(char op, int a, int b) {
    if (op == 'o') {
      float yaw = camera.yaw - a * 3f;
      camera.yaw = yaw - 2048 * (float) Math.floor(yaw / 2048);
      camera.pitch = clamp(camera.pitch + b * 2f, 60, 490);
    } else if (op == 'z') {
      camera.distance = clamp(camera.distance * (float) Math.pow(1.14, clamp(a, -12, 12)), 360, 5400);
    } else {
      float angle = camera.yaw * ReplayMotion.ANGLE;
      float sin = (float) Math.sin(angle), cos = (float) Math.cos(angle);
      float scale = camera.distance / (ReplayRaster.FOCAL * 128);
      float right = -a * scale;
      float away = b * scale / Math.max(.25f, (float) Math.sin(camera.pitch * ReplayMotion.ANGLE));
      camera.x = clamp(camera.x + right * cos - away * sin, -10, 10);
      camera.y = clamp(camera.y + right * sin + away * cos, -10, 10);
    }
  }
}
