package se.sandr.killcam;

final class DeathAck {
  private enum State { READY, MARKING, CONFIRMING, FAILED }
  private State state = State.READY;

  void reset() { state = State.READY; }
  boolean ready() { return state == State.READY; }
  boolean failed() { return state == State.FAILED; }
  void markerQueued() { if (ready()) state = State.MARKING; }
  void markerResult(boolean ok) {
    if (state == State.MARKING) state = ok ? State.READY : State.FAILED;
  }
  void confirmQueued() { if (ready()) state = State.CONFIRMING; }
  boolean confirmResult(boolean ok) {
    if (state != State.CONFIRMING) return false;
    state = ok ? State.READY : State.FAILED;
    return ok;
  }
}
