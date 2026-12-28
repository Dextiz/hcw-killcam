package se.sandr.killcam;

import se.sandr.killcam.ReplayMotion.Flight;
import se.sandr.killcam.ReplayFlightIndex.Event;
import se.sandr.killcam.ReplayFlightIndex.Kind;

final class FlightFixture {
  static Flight flight(ReplayClip clip, ReplayClip.Frame frame, ReplayMotion player, ReplayMotion opponent,
      ReplayGround ground) {
    return new Flight(aligned(clip, Event.base(clip, frame)), new ReplayMotion.Paths(clip, player, opponent,
        new ReplayCrowdMotion(clip)), ground, null);
  }

  static Flight flight(ReplayClip clip, ReplayCrowd.Shot shot, ReplayGround ground) {
    return flight(clip, Event.crowd(clip, shot, Kind.RECORDED), ground);
  }

  static Flight flight(ReplayClip clip, Event event, ReplayGround ground) {
    return new Flight(aligned(clip, event), new ReplayMotion.Paths(clip, new ReplayMotion(clip, false),
        new ReplayMotion(clip, true), new ReplayCrowdMotion(clip)), ground, null);
  }
  static Event aligned(ReplayClip clip, Event event) {
    if (event.kind != Kind.RECORDED) return event;
    var index = new ReplayFlightIndex(clip);
    ReplayImpacts.align(clip, index);
    return index.all.stream().filter(e -> e.identity() == event.identity()).findFirst().orElse(event);
  }
}
