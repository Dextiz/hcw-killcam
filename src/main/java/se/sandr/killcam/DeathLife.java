package se.sandr.killcam;

enum DeathLife {
  AWAIT_ZERO, ZERO, RECOVERED, CONFIRMED;

  DeathLife health(int hp) {
    return this == AWAIT_ZERO && hp == 0 ? ZERO : this == ZERO && hp > 0 ? RECOVERED : this;
  }
}
