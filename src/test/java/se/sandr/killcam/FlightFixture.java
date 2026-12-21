package se.sandr.killcam;

import se.sandr.killcam.ReplayMotion.Flight;

final class FlightFixture {
  static Flight flight(ReplayClip clip, ReplayClip.Frame frame, ReplayMotion player, ReplayMotion opponent,
      ReplayGround ground) {
    return new Flight(clip, frame, player, opponent, ground, new ReplayImpacts(clip), new ReplayCrowdMotion(clip));
  }

  static Flight flight(ReplayClip clip, ReplayCrowd.Shot shot, ReplayGround ground) {
    return new Flight(clip, shot, ground, new ReplayMotion(clip, false), new ReplayMotion(clip, true),
        new ReplayImpacts(clip), new ReplayCrowdMotion(clip));
  }
}
