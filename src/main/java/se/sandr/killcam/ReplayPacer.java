package se.sandr.killcam;

/** Pace by presentation deadlines, never enqueue catch-up frames. */
final class ReplayPacer {
  private static final long MS = 1_000_000L;
  private long deadline, cost;

  long delay(long start, long end, boolean active) {
    if (!active) {
      deadline = cost = 0;
      return 20 * MS;
    }
    long work = Math.max(0, end - start);
    // Lower cadence for expensive scenes; recover gradually.
    cost = Math.max(work, cost * 7 / 8);
    long period = cost <= 13 * MS ? 20 * MS : cost <= 19 * MS ? 25 * MS
        : cost <= 26 * MS ? 33 * MS : Math.min(60 * MS, cost + 8 * MS);
    if (deadline == 0 || start - deadline >= period) deadline = start;
    deadline += period;
    if (deadline <= end) deadline = end + 4 * MS;
    return Math.max(2 * MS, deadline - end);
  }
}
