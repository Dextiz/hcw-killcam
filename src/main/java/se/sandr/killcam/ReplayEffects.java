package se.sandr.killcam;

import static java.lang.Math.*;
import static net.runelite.api.Constants.CLIENT_TICK_LENGTH;
import static se.sandr.killcam.PovTrack.*;
import static se.sandr.killcam.ReplayEffects.Phase.*;
import java.util.*;
import java.util.List;
import net.runelite.api.Client;
import net.runelite.api.Preferences;
import net.runelite.api.events.*;

final class ReplayEffects {
  private ReplayEffects() {}

  enum Phase { PAUSED, RUNNING, SEEK, PAUSE, RESUME, RESTART, STOPPED }

  private static boolean valid(int[] cue) {
    return cue.length == 4 && PovSchema.sound(cue[0], cue[1], cue[2], cue[3]);
  }

  static final class Capture {
    private static final int MAX_PENDING = 64;
    private final List<Row> pending = new ArrayList<>();
    private Buffer buffer;
    private int cycle, listenerX, listenerY;

    synchronized void suspend() {
      pending.clear();
      buffer = null;
    }

    synchronized void tick(Buffer target, long now, int gameCycle, int x, int y) {
      if (target != buffer) pending.clear();
      buffer = target;
      cycle = gameCycle;
      listenerX = x;
      listenerY = y;
      for (int i = 0; i < pending.size(); ) {
        if (cycle - pending.get(i).t < 0) i++;
        else save(now, pending.remove(i).v);
      }
    }

    void sound(SoundEffectPlayed e, long now) {
      if (!e.isConsumed()) queue(now, e.getSoundId(), e.getDelay(), 0, 0, -1);
    }

    void area(AreaSoundEffectPlayed e, long now) {
      if (!e.isConsumed() && e.getRange() >= 0)
        queue(now, e.getSoundId(), e.getDelay(), e.getSceneX(), e.getSceneY(), e.getRange());
    }

    private synchronized void queue(long now, int id, int delay, int x, int y, int range) {
      if (buffer == null || delay > ReplayClip.LENGTH / CLIENT_TICK_LENGTH
          || x < 0 || y < 0 || !PovSchema.sound(id, x, y, range)) return;
      if (delay <= 0) save(now, new int[]{id, x, y, range});
      else if (pending.size() < MAX_PENDING)
        pending.add(new Row(cycle + delay, new int[]{id, x, y, range}));
    }

    // Convert each private row once at delivery, after the listener has moved.
    private void save(long now, int[] cue) {
      if (cue[3] >= 0) {
        cue[1] -= listenerX;
        cue[2] -= listenerY;
      }
      if (valid(cue)) buffer.put(SOUND, now, cue);
    }
  }

  static final class Timeline {
    static final int MAX_PER_TICK = 12;
    private static final int MAX_LAG_MS = 200;
    private final List<Row> events;
    private int start, end, next, position;
    private long paintedAt;
    private Phase phase = PAUSED;

    Timeline(ReplayClip clip, int time) {
      events = clip.pov.rows(SOUND);
      start = clip.availableFrom;
      end = clip.availableUntil();
      seek(time);
    }

    private void seek(int time) {
      position = max(start, min(end, time));
      next = firstAtOrAfter(position);
    }

    synchronized void range(int from, int until) {
      start = from;
      end = until;
      if (position > end) {
        if (phase == RUNNING) phase = PAUSED;
        seek(end);
      } else next = max(next, firstAtOrAfter(from));
    }

    private int firstAtOrAfter(int time) {
      return ReplayClip.lastAt(events, time - 1, event -> event.t) + 1;
    }

    synchronized void control(char op, int value, boolean playing, int time) {
      if (phase == STOPPED) return;
      if (op == 't' || op == 'd') {
        seek(op == 't' ? value : time + value);
        phase = SEEK;
      } else if (op == 'p') {
        if (time >= end && phase != RESTART) {
          seek(start);
          phase = RESTART;
        } else {
          boolean pause = phase == PAUSED || phase == RUNNING
              ? playing : phase == RESUME || phase == RESTART;
          phase = pause ? PAUSE : RESUME;
        }
      }
    }

    synchronized void present(int time, boolean playing, long now) {
      if (phase == STOPPED || phase == SEEK && (playing || time < position)) return;
      if (phase == PAUSE && playing) {
        if (time >= position) return;
        seek(start);
      }
      if (!playing && (phase == RESTART || phase == RESUME && time != end)) return;
      if (time < position) seek(time);
      boolean tail = time == end && (phase == RUNNING || phase == RESUME);
      phase = playing || tail ? RUNNING : PAUSED;
      position = min(end, time);
      paintedAt = now;
    }

    private synchronized Row due(long now, boolean audible) {
      if (phase != RUNNING) return null;
      while (next < events.size()) {
        Row cue = events.get(next);
        if (cue.t > position) return null;
        next++;
        if (audible && position-cue.t+max(0, now-paintedAt) <= MAX_LAG_MS) return cue;
      }
      return null;
    }

    synchronized void stop() { phase = STOPPED; }
  }

  /** RuneLite native sound hooks synchronous on client thread. */
  static final class Output {
    private boolean emitting;

    boolean emitting() { return emitting; }

    void alert(Client client, int id, int volume) {
      emitting = true;
      try {
        client.playSoundEffect(id, volume);
      } finally {
        emitting = false;
      }
    }

    void tick(Client client, Timeline timeline, int volume, long now) {
      for (int i = 0; i < Timeline.MAX_PER_TICK; i++) {
        Row row = timeline.due(now, volume > 0);
        if (row == null) return;
        try {
          play(client, row.v, volume);
        } catch (RuntimeException | LinkageError unavailable) {}
      }
    }

    private void play(Client client, int[] v, int volume) {
      if (!valid(v)) return;
      Preferences prefs = client.getPreferences();
      if (prefs == null) return;
      emitting = true;
      try {
        boolean positional = v[3] >= 0;
        int base = positional ? prefs.getAreaSoundEffectVolume() : prefs.getSoundEffectVolume();
        if (base <= 0) return;
        if (positional) {
          var listener = client.getLocalPlayer();
          var pos = listener == null ? null : listener.getLocalLocation();
          if (pos == null) return;
          int x = pos.getSceneX() + v[1], y = pos.getSceneY() + v[2];
          if (x < 0 || x > 255 || y < 0 || y > 255) return;
          if (volume >= 100) {
            client.playSoundEffect(v[0], x, y, v[3], 0);
            return;
          }
          // Per-effect volume is not available on the positional overload.
          int distance = abs(v[1]) + abs(v[2]) - 1;
          if (distance > 0) {
            if (distance >= v[3]) return;
            base = base * (v[3] - distance) / v[3];
            if (base == 0) return;
          }
        } else if (volume >= 100) {
          client.playSoundEffect(v[0]);
          return;
        }

        int level = max(1, round(base * volume / 100f)), previous = prefs.getSoundEffectVolume();
        boolean override = previous > 0 && previous != level;
        try {
          if (override) prefs.setSoundEffectVolume(level);
          client.playSoundEffect(v[0], level);
        } finally {
          if (override) prefs.setSoundEffectVolume(previous);
        }
      } finally {
        emitting = false;
      }
    }
  }
}
