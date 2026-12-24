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
import se.sandr.killcam.cache.io.InputStream;

public class Region
{
	public static final int X = 64;
	public static final int Y = 64;
	public static final int Z = 4;

	private final int baseX;
	private final int baseY;

	private final int[][][] tileHeights = new int[Z][X][Y];
	private final byte[][][] tileSettings = new byte[Z][X][Y];
	private final short[][][] overlayIds = new short[Z][X][Y];
	private final byte[][][] overlayPaths = new byte[Z][X][Y];
	private final byte[][][] overlayRotations = new byte[Z][X][Y];
	private final short[][][] underlayIds = new short[Z][X][Y];

	private final List<Location> locations = new ArrayList<>();

	private Region(int id)
	{
		this(id >> 8 & 255, id & 255);
	}

	private Region(int x, int y)
	{
		this.baseX = x << 6;
		this.baseY = y << 6;
	}

	/** Publish a region only after both archives decode successfully. */
	public static Region read(int id, byte[] terrain, byte[] locs)
	{
		Region region = new Region(id);
		region.loadTerrain(terrain);
		if (locs != null) region.loadLocations(locs);
		return region;
	}

	/** Decode directly into the compact region arrays; no temporary objects for 16,384 tiles. */
	private void loadTerrain(byte[] bytes)
	{
		InputStream in = new InputStream(bytes);
		for (int z = 0; z < Z; z++)
		{
			for (int x = 0; x < X; x++)
			{
				for (int y = 0; y < Y; y++)
				{
					int attribute;
					while ((attribute = in.readUnsignedShort()) > 1)
					{
						if (attribute <= 49)
						{
							overlayIds[z][x][y] = in.readShort();
							overlayPaths[z][x][y] = (byte) ((attribute - 2) / 4);
							overlayRotations[z][x][y] = (byte) (attribute - 2 & 3);
						}
						else if (attribute <= 81) tileSettings[z][x][y] = (byte) (attribute - 49);
						else underlayIds[z][x][y] = (short) (attribute - 81);
					}
					int height;
					if (attribute == 0)
						height = z == 0 ? HeightCalc.calculate(baseX + x + 0xe3b7b, baseY + y + 0x87cce) : 30;
					else
					{
						height = in.readUnsignedByte();
						if (height == 1) height = 0;
					}
					int below = z == 0 ? 0 : tileHeights[z - 1][x][y];
					tileHeights[z][x][y] = below - height * 8;
				}
			}
		}
	}

	/** The cache stores delta-coded IDs and relative positions. Convert once to world tiles. */
	private void loadLocations(byte[] bytes)
	{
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

	public int getTileHeight(int z, int x, int y)
	{
		return tileHeights[z][x][y];
	}

	public byte getTileSetting(int z, int x, int y)
	{
		return tileSettings[z][x][y];
	}

	public int getOverlayId(int z, int x, int y)
	{
		return overlayIds[z][x][y] & 0x7FFF;
	}

	public byte getOverlayPath(int z, int x, int y)
	{
		return overlayPaths[z][x][y];
	}

	public byte getOverlayRotation(int z, int x, int y)
	{
		return overlayRotations[z][x][y];
	}

	public int getUnderlayId(int z, int x, int y)
	{
		return underlayIds[z][x][y] & 0x7FFF;
	}

	public List<Location> getLocations()
	{
		return locations;
	}
}
