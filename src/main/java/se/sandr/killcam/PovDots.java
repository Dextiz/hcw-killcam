package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;

import java.util.Arrays;
import java.util.Map;
import net.runelite.api.Actor;
import net.runelite.api.Player;

final class PovDots {
  private final int[] entries = new int[WIDTHS[DOTS]];

  void read(Map<? extends Actor, Integer> roster, int team, Buffer out, long t) {
    read(roster, Integer::intValue, team, out, t);
  }

  <T> void read(Map<? extends Actor, T> roster, java.util.function.ToIntFunction<T> key,
      int team, Buffer out, long t) {
    int n = 0;
    for (var actor : roster.entrySet()) {
      if (!(actor.getKey() instanceof Player) || n == entries.length) continue;
      int id = key.applyAsInt(actor.getValue());
      if (id < 0) continue;
      Player other = (Player) actor.getKey();
      int role =
          other.isFriend()
              ? 3
              : team != 0 && team == other.getTeam()
                  ? 4
                  : other.isFriendsChatMember() ? 5 : other.isClanMember() ? 6 : 2;
      if (role == 2) continue;
      entries[n++] = id;
      entries[n++] = role;
    }
    out.put(DOTS, t, n == 0 ? NONE : Arrays.copyOf(entries, n));
  }

  static int sprite(int[] entries, int key) {
    for (int i = 0; i < entries.length; i += 2) if (entries[i] == key) return entries[i + 1];
    return 2;
  }
}
