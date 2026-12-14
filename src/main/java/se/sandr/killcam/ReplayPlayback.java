package se.sandr.killcam;

import static se.sandr.killcam.ReplayMotion.clamp;

final class ReplayPlayback {
  static final class Camera {
    float yaw, pitch, distance, x, y;

    Camera(float yaw, float pitch, float distance) {
      this.yaw = yaw;
      this.pitch = pitch;
      this.distance = distance;
    }
  }

  final int duration, start;
  final int closeDelay;
  boolean playing = true, finished;
  Camera camera;
  int speed = 2;
  private long anchor;
  private int position;

  ReplayPlayback(ReplayClip clip, long now) {
    duration = clip.duration;
    position = start = clip.availableFrom;
    closeDelay = clip.test ? 3000 : 0;
    anchor = now;
  }

  int time(long now) {
    return (int) Math.min(duration, position + (playing ? Math.max(0, now - anchor) * speed / 2 : 0));
  }

  void advance(long now) {
    if (playing && time(now) == duration) {
      position = duration;
      anchor = now;
      playing = false;
      finished = true;
    }
  }

  boolean expired(long now) { return finished && now - anchor >= closeDelay; }

  void control(char op, int a, int b, ReplayScene scene, long now) {
    position = time(now);
    anchor = now;
    finished = false;
    switch (op) {
      case 'p':
        if (position == duration) {
          position = start;
          playing = true;
        } else playing = !playing;
        break;
      case 't':
      case 'd':
        position = Math.max(start, Math.min(duration, op == 't' ? a : position + a));
        playing = false;
        break;
      case 's':
        speed = speed == 2 ? 1 : speed == 1 ? 4 : 2;
        break;
      case 'r':
        camera = null;
        break;
      case 'o':
      case 'z':
      case 'm':
        if (camera == null) camera = scene.camera(position);
        moveCamera(op, a, b);
        break;
      default:
        break;
    }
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
