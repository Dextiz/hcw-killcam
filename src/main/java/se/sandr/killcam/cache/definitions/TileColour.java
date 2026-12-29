/*
 * Copyright (c) 2016-2017, Adam <Adam@sigterm.info>
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
 * ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package se.sandr.killcam.cache.definitions;

public final class TileColour {
  private int hue, saturation, lightness, weight, count;

  public TileColour() {}

  public TileColour(int rgb, boolean weighted) {
    int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
    int min = Math.min(r, Math.min(g, b)), max = Math.max(r, Math.max(g, b));
    int sum = min + max, scale = Math.min(sum, 512 - sum);
    double range = max - min, h = 0, s = 0;
    if (range != 0) {
      s = range / scale;
      if (max == r) h = (g - b) / range;
      else if (max == g) h = 2 + (b - r) / range;
      else h = 4 + (r - g) / range;
      h /= 6;
    }

    saturation = Math.min(255, (int) (s * 256));
    lightness = sum / 2;
    weight = weighted ? Math.max(1, (int) (s * scale)) : 256;
    hue = (int) (weight * h);
    count = 1;
  }

  public void add(TileColour color, int sign) {
    if (color == null) return;
    hue += sign * color.hue;
    weight += sign * color.weight;
    saturation += sign * color.saturation;
    lightness += sign * color.lightness;
    count += sign * color.count;
  }

  public int packed() {
    if (count == 0) return 0;
    int light = lightness / count, sat = saturation / count;
    if (light > 179) sat >>= 1;
    if (light > 192) sat >>= 1;
    if (light > 217) sat >>= 1;
    if (light > 243) sat >>= 1;
    return (hue * 256 / weight / 4 & 63) << 10 | sat / 32 << 7 | light / 2;
  }
}
