package se.sandr.killcam;

import java.util.UUID;

/** An upload may only be retried under the consent and login that created it. */
final class ReplayUpload {
  final long mode, session;
  final UUID id = UUID.randomUUID();
  final int total;
  // Only the replay worker adapts these filtered bytes, before a POST or after a 413.
  byte[] bytes;
  boolean waitingForRelay, reduced;
  int retries;

  ReplayUpload(long mode, long session, int total, byte[] bytes) {
    this.mode = mode;
    this.session = session;
    this.total = total;
    this.bytes = bytes;
  }

  static boolean temporary(int status) {
    return status == 0 || status == 408 || status == 429 || status >= 500 && status < 600;
  }
}
