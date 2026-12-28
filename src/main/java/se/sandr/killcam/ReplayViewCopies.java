package se.sandr.killcam;

import java.util.Arrays;
import java.util.List;
import se.sandr.killcam.RecentDeaths.Death;

final class ReplayViewCopies {
  static boolean candidate(Death shared, ReplayFiles.Identity remote, String name) {
    return remote.id.getMostSignificantBits() == 0 && remote.id.getLeastSignificantBits() > 0
        && shared.pk == remote.pk && shared.receivedAt > 0 && remote.receivedAt > 0
        && Math.abs(shared.receivedAt - remote.receivedAt) <= RecentDeaths.MAX_CLIP_DELAY_MS
        && name != null && shared.player.equals(RecentDeaths.playerKey(name));
  }

  static Death match(List<Death> recent, Death remote) {
    if (remote == null || !remote.fromRelay || remote.kind != ReplayDetails.HCW
        || remote.playbackPov() == null) return null;
    Death found = null;
    for (Death local : recent) {
      Death shared = local.shared;
      if (shared == null || local.fromRelay || !shared.fromRelay || !local.id.equals(shared.id)
          || shared.id.getMostSignificantBits() == 0 || shared.kind != remote.kind
          || shared.revision != remote.revision || !candidate(shared, remote, remote.player)
          || !Arrays.equals(shared.data, remote.data)
          || !Arrays.equals(shared.playbackScene(), remote.playbackScene())
          || !Arrays.equals(shared.playbackPov(), remote.playbackPov())) continue;
      if (found != null) return null;
      found = shared;
    }
    return found;
  }
}
