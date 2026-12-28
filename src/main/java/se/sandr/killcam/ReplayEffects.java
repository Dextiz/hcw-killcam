package se.sandr.killcam;

import static net.runelite.api.Constants.CLIENT_TICK_LENGTH;
import static se.sandr.killcam.PovTrack.SOUND;

import java.util.ArrayList;
import java.util.List;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.Preferences;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.events.AreaSoundEffectPlayed;
import net.runelite.api.events.SoundEffectPlayed;

final class ReplayEffects {
  private ReplayEffects() {}

  static final class Capture {
    private static final int MAX_PENDING = 64;

    private static final class Pending {
      final int due, id, x, y, range;

      Pending(int due, int id, int x, int y, int range) {
        this.due = due;
        this.id = id;
        this.x = x;
        this.y = y;
        this.range = range;
      }
    }

    private final List<Pending> pending = new ArrayList<>();
    private PovTrack.Buffer buffer;
    private int cycle, listenerX, listenerY;

    synchronized void suspend() {
      pending.clear();
      buffer = null;
    }

    synchronized void tick(PovTrack.Buffer target, long now, int gameCycle, int x, int y) {
      if (target != buffer) pending.clear();
      buffer = target;
      cycle = gameCycle;
      listenerX = x;
      listenerY = y;
      for (int i = 0; i < pending.size(); ) {
        Pending event = pending.get(i);
        if (cycle - event.due < 0) {
          i++;
          continue;
        }
        pending.remove(i);
        save(now, event.id, event.x, event.y, event.range);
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
      if (buffer == null
          || id < 0
          || id >= 65535
          || delay > ReplayClip.LENGTH / CLIENT_TICK_LENGTH
          || x < 0
          || x > 255
          || y < 0
          || y > 255
          || range > 255) return;
      if (delay <= 0) save(now, id, x, y, range);
      else if (pending.size() < MAX_PENDING)
        pending.add(new Pending(cycle + delay, id, x, y, range));
    }

    private void save(long now, int id, int x, int y, int range) {
      int dx = range < 0 ? 0 : x - listenerX;
      int dy = range < 0 ? 0 : y - listenerY;
      if (PovSchema.sound(id, dx, dy, range)) buffer.put(SOUND, now, id, dx, dy, range);
    }
  }

  static final class Timeline {
    private enum Request { SEEK, PAUSE, RESUME, RESTART }
    static final int MAX_PER_TICK = 12;
    private static final int MAX_LAG_MS = 200;
    private static final org.slf4j.Logger LOG =
        org.slf4j.LoggerFactory.getLogger(ReplayEffects.class);
    private final List<PovTrack.Row> events;
    private int start, end, next, position;
    private long paintedAt;
    private boolean running, stopped;
    private Request pending;
    private int dispatched, muted, missed, failed, maxFrameGap;

    Timeline(ReplayClip clip) {
      this(clip, clip.availableFrom);
    }

    Timeline(ReplayClip clip, int time) {
      events = clip.pov.rows(SOUND);
      start = clip.availableFrom;
      end = clip.availableUntil();
      seek(time);
    }

    private void seek(int time) {
      position = Math.max(start, Math.min(end, time));
      next = firstAtOrAfter(position);
    }

    synchronized void range(int from, int until) {
      start = from;
      end = until;
      if (position > end) {
        running = false;
        seek(end);
      } else next = Math.max(next, firstAtOrAfter(from));
    }

    private int firstAtOrAfter(int time) {
      int lo = 0, hi = events.size();
      while (lo < hi) {
        int mid = (lo + hi) >>> 1;
        if (events.get(mid).t < time) lo = mid + 1;
        else hi = mid;
      }
      return lo;
    }

    synchronized void control(char op, int value, boolean playing, int time) {
      if (op == 't' || op == 'd') {
        running = false;
        pending = Request.SEEK;
        seek(op == 't' ? value : time + value);
      } else if (op == 'p') {
        running = false;
        boolean starting = pending == Request.RESUME || pending == Request.RESTART;
        if (time >= end && pending != Request.RESTART) {
          seek(start);
          pending = Request.RESTART;
        } else pending = (pending == null ? playing : starting) ? Request.PAUSE : Request.RESUME;
      }
    }

    synchronized void present(int time, boolean playing, long now) {
      if (stopped || pending == Request.SEEK && (playing || time < position)) return;
      if (pending == Request.PAUSE && playing) {
        if (time >= position) return;
        seek(start);
      }
      if (pending == Request.RESTART && !playing) return;
      if (pending == Request.RESUME && !playing && time != end) return;
      if (time < position) seek(time);
      running = playing || (running || pending == Request.RESUME) && time == end;
      pending = null;
      position = Math.min(end, time);
      paintedAt = now;
    }

    synchronized PovTrack.Row poll(long now) {
      if (!running || stopped) return null;
      while (next < events.size()) {
        PovTrack.Row cue = events.get(next);
        if (cue.t > position) return null;
        next++;
        int gap = position - cue.t;
        if (gap + Math.max(0, now - paintedAt) <= MAX_LAG_MS) {
          maxFrameGap = Math.max(maxFrameGap, gap);
          return cue;
        }
        missed++;
      }
      return null;
    }

    synchronized void muteDue() {
      if (!running || stopped) return;
      while (next < events.size() && events.get(next).t <= position) {
        next++;
        muted++;
      }
    }

    synchronized void result(boolean sent, boolean error) {
      if (error) failed++;
      else if (sent) dispatched++;
      else muted++;
    }

    synchronized void stop() {
      if (stopped) return;
      stopped = true;
      LOG.debug(
          "Real View sound playback queued={} muted={} late={} errors={} maxFrameGapMs={}",
          dispatched,
          muted,
          missed,
          failed,
          maxFrameGap);
    }
  }

  /** RuneLite native sound hooks synchronous on client thread. */
  static final class Output {
    private boolean emitting;

    boolean emitting() {
      return emitting;
    }

    void alert(Client client, int id, int volume) {
      emitting = true;
      try {
        client.playSoundEffect(id, volume);
      } finally {
        emitting = false;
      }
    }

    void tick(Client client, Timeline timeline, int volume, long now) {
      if (volume <= 0) {
        timeline.muteDue();
        return;
      }
      for (int i = 0; i < Timeline.MAX_PER_TICK; i++) {
        PovTrack.Row row = timeline.poll(now);
        if (row == null) return;
        try {
          timeline.result(play(client, row.v, volume), false);
        } catch (RuntimeException | LinkageError unavailable) {
          timeline.result(false, true);
        }
      }
    }

    private boolean play(Client client, int[] v, int volume) {
      if (v.length != 4 || !PovSchema.sound(v[0], v[1], v[2], v[3])) return false;
      Preferences prefs = client.getPreferences();
      if (prefs == null) return false;
      emitting = true;
      try {
        if (v[3] < 0) {
          int base = prefs.getSoundEffectVolume();
          if (base <= 0) return false;
          if (volume < 100) return scaled(client, prefs, v[0], base, volume);
          client.playSoundEffect(v[0]);
        } else {
          int base = prefs.getAreaSoundEffectVolume();
          if (base <= 0) return false;
          Player listener = client.getLocalPlayer();
          LocalPoint pos = listener == null ? null : listener.getLocalLocation();
          if (pos == null) return false;
          int x = pos.getSceneX() + v[1], y = pos.getSceneY() + v[2];
          if (x < 0 || x > 255 || y < 0 || y > 255) return false;
          if (volume < 100) {
            // The positional overload has no per-effect gain. Apply the recorded distance here.
            int distance = Math.max(0, Math.abs(v[1]) + Math.abs(v[2]) - 1);
            if (distance > 0 && distance >= v[3]) return false;
            if (distance > 0) base = base * (v[3] - distance) / v[3];
            return scaled(client, prefs, v[0], base, volume);
          }
          client.playSoundEffect(v[0], x, y, v[3], 0);
        }
        return true;
      } finally {
        emitting = false;
      }
    }

    private boolean scaled(Client client, Preferences prefs, int id, int base, int volume) {
      if (base <= 0) return false;
      int level = Math.max(1, Math.round(base * volume / 100f));
      int previous = prefs.getSoundEffectVolume();
      // RuneLite uses the client volume instead of the argument when effects are enabled.
      boolean override = previous > 0 && previous != level;
      try {
        if (override) prefs.setSoundEffectVolume(level);
        client.playSoundEffect(id, level);
        return true;
      } finally {
        if (override) prefs.setSoundEffectVolume(previous);
      }
    }
  }
}
