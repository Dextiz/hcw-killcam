package se.sandr.killcam;


final class PovProjectiles {
  static final int CYCLE = 20, RANGE = 24 * 128, MAX_ACTIVE = 96;
  static final int KEY = 0, EFFECT = 1, AGE = 2, LIFE = 3, X = 4, Y = 5, Z = 6, YAW = 7;

  static float turn(int from, int to, float t) {
    return from + (((to - from + 1024) & 2047) - 1024) * t;
  }

  static final class Paths {
    private final int[] effects = new int[MAX_ACTIVE], ages = new int[MAX_ACTIVE], lives = new int[MAX_ACTIVE];
    private final float[] xs = new float[MAX_ACTIVE], ys = new float[MAX_ACTIVE];
    private int count;

    void clear() { count = 0; }

    void add(int id, int age, int life, float x, float y) {
      if (count == MAX_ACTIVE) return;
      effects[count] = id;
      ages[count] = age;
      lives[count] = life;
      xs[count] = x;
      ys[count++] = y;
    }

    boolean match(int id, int age, int life, float x, float y) {
      int best = -1;
      float distance = 4 * 128;
      for (int i = 0; i < count; i++) {
        if (effects[i] != id || Math.abs(lives[i] - life) > CYCLE) continue;
        int dt = Math.abs(ages[i] - age);
        if (dt > 5 * CYCLE) continue;
        float error = Math.max(Math.abs(xs[i] - x), Math.abs(ys[i] - y)) + dt;
        if (error < distance) {
          best = i;
          distance = error;
        }
      }
      if (best < 0) return false;
      effects[best] = -1;
      return true;
    }
  }

  private PovProjectiles() {}
}
