package se.sandr.killcam;

import se.sandr.killcam.ReplayMotion.Flight;

final class FlightFixture {
  static java.util.List<ReplayFlightIndex.Event> recover(ReplayClip clip) {
    return ReplayCasts.recover(clip, new ReplayFlightIndex(clip));
  }

  static Flight flight(ReplayClip clip, ReplayClip.Frame frame, ReplayMotion player, ReplayMotion opponent,
      ReplayGround ground) {
    return new Flight(clip, aligned(clip, frame), ground, player, opponent, new ReplayCrowdMotion(clip));
  }

  static Flight flight(ReplayClip clip, ReplayCrowd.Shot shot, ReplayGround ground) {
    return new Flight(clip, aligned(clip, shot), ground, new ReplayMotion(clip, false), new ReplayMotion(clip, true),
        new ReplayCrowdMotion(clip));
  }
  static ReplayFlightIndex.Event aligned(ReplayClip clip, Object wire) {
    var index = new ReplayFlightIndex(clip);
    ReplayImpacts.align(clip, index.events);
    for (var event : index.events) if (event.wire == wire) return event;
    return wire instanceof ReplayClip.Frame ? ReplayFlightIndex.Event.base(clip, (ReplayClip.Frame) wire)
        : ReplayFlightIndex.Event.crowd(clip, (ReplayCrowd.Shot) wire);
  }
}
