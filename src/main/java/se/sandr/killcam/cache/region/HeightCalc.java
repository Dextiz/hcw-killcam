/**
 * Copyright (c) 2015 Kyle Friz
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package se.sandr.killcam.cache.region;

public class HeightCalc {
  private static final int[] COS = new int[2048];
  static {
    java.util.Arrays.setAll(COS, i -> (int) (65536 * Math.cos(i * Math.toRadians(360.0 / COS.length))));
  }

  public static int calculate(int x, int y) {
    int noise = interpolateNoise(x + 45365, y + 91923, 4) - 128
        + (interpolateNoise(x + 10294, y + 37821, 2) - 128 >> 1)
        + (smoothedNoise1(x, y) - 128 >> 2);
    return Math.max(10, Math.min(60, 35 + (int) (noise * .3)));
  }

  public static int interpolateNoise(int x, int y, int frequency) {
    int row = y / frequency;
    return interpolate(horizontal(x, row, frequency), horizontal(x, row + 1, frequency),
        y & frequency - 1, frequency);
  }

  private static int horizontal(int x, int row, int frequency) {
    int col = x / frequency;
    return interpolate(smoothedNoise1(col, row), smoothedNoise1(col + 1, row), x & frequency - 1, frequency);
  }

  public static int smoothedNoise1(int x, int y) {
    int corners = noise(x - 1, y - 1) + noise(x + 1, y - 1) + noise(x - 1, 1 + y) + noise(x + 1, y + 1);
    int sides = noise(x - 1, y) + noise(1 + x, y) + noise(x, y - 1) + noise(x, 1 + y);
    int center = noise(x, y);
    return center / 4 + sides / 8 + corners / 16;
  }

  public static int noise(int x, int y) {
    int n = x + y * 57;
    n ^= n << 13;
    return ((n * (n * n * 15731 + 789221) + 1376312589) & Integer.MAX_VALUE) >> 19 & 255;
  }

  public static int interpolate(int a, int b, int x, int y) {
    int f = 65536 - COS[1024 * x / y] >> 1;
    return (f * b >> 16) + (a * (65536 - f) >> 16);
  }

}
