/*
 * Copyright (c) 2016-2017, Adam <Adam@sigterm.info>
 * Copyright (c) 2017, Adam <Adam@sigterm.info> (map and location decoders)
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
package se.sandr.killcam.cache.region;

import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import static java.util.Objects.checkIndex;
import se.sandr.killcam.cache.io.InputStream;

public class Region {
  public static final int X = 64, Y = 64, Z = 4;
  private static final int AREA = X * Y, COUNT = Z * AREA;
  private final int baseX, baseY;
  // Four signed displacements of at most 255 steps of eight fit in a short.
  private final short[] heights = new short[COUNT];
  private final byte[] settings = new byte[COUNT], shapes = new byte[COUNT];
  private final short[] overlays = new short[COUNT], underlays = new short[COUNT];
  @Getter private final List<Location> locations = new ArrayList<>();

  private Region(int id) {
    baseX = (id >> 8 & 255) * X;
    baseY = (id & 255) * Y;
  }

  public static Region read(int id, byte[] terrain, byte[] locs) {
    Region region = new Region(id);
    region.loadTerrain(new InputStream(terrain));
    if (locs != null) region.loadLocations(locs);
    return region;
  }

  private void loadTerrain(InputStream in) {
    for (int i = 0; i < COUNT; i++) {
      int attribute;
      while ((attribute = in.readUnsignedShort()) > 1) {
        if (attribute <= 49) {
          overlays[i] = in.readShort();
          shapes[i] = (byte) (attribute - 2);
        } else if (attribute <= 81) settings[i] = (byte) (attribute - 49);
        else underlays[i] = (short) (attribute - 81);
      }
      int height = attribute == 1 ? in.readUnsignedByte() : i >= AREA ? 30 :
          HeightCalc.calculate(baseX + i / Y + 0xe3b7b, baseY + i % Y + 0x87cce);
      if (attribute == 1 && height == 1) height = 0;
      heights[i] = (short) ((i >= AREA ? heights[i - AREA] : 0) - 8 * height);
    }
  }

  private void loadLocations(byte[] bytes) {
    InputStream in = new InputStream(bytes);
    int id = -1, idOffset;
    while ((idOffset = in.readUnsignedIntSmartShortCompat()) != 0)
    {
      id += idOffset;
      int position = 0, positionOffset;
      while ((positionOffset = in.readUnsignedShortSmart()) != 0)
      {
        position += positionOffset - 1;
        int x = baseX + (position >> 6 & 0x3F), y = baseY + (position & 0x3F);
        int plane = position >> 12 & 0x3;
        int attributes = in.readUnsignedByte();
        locations.add(new Location(id, attributes >> 2, attributes & 0x3, new Position(x, y, plane)));
      }
    }
  }

  private static int index(int z, int x, int y) {
    return checkIndex(z, Z) * AREA + checkIndex(x, X) * Y + checkIndex(y, Y);
  }

  public int getTileHeight(int z, int x, int y) { return heights[index(z, x, y)]; }
  public byte getTileSetting(int z, int x, int y) { return settings[index(z, x, y)]; }
  public int getOverlayId(int z, int x, int y) { return overlays[index(z, x, y)] & 0x7fff; }
  public byte getOverlayPath(int z, int x, int y) { return (byte) (shapes[index(z, x, y)] >> 2); }
  public byte getOverlayRotation(int z, int x, int y) { return (byte) (shapes[index(z, x, y)] & 3); }
  public int getUnderlayId(int z, int x, int y) { return underlays[index(z, x, y)] & 0x7fff; }
}
