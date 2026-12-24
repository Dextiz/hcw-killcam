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
package se.sandr.killcam.cache.region;

import java.util.ArrayList;
import java.util.List;
import se.sandr.killcam.cache.definitions.LocationsDefinition;
import se.sandr.killcam.cache.definitions.MapDefinition;
import se.sandr.killcam.cache.definitions.MapDefinition.Tile;
import static se.sandr.killcam.cache.definitions.MapDefinition.X;
import static se.sandr.killcam.cache.definitions.MapDefinition.Y;
import static se.sandr.killcam.cache.definitions.MapDefinition.Z;

public class Region
{


	private final int baseX;
	private final int baseY;

	private final int[][][] tileHeights = new int[Z][X][Y];
	private final byte[][][] tileSettings = new byte[Z][X][Y];
	private final short[][][] overlayIds = new short[Z][X][Y];
	private final byte[][][] overlayPaths = new byte[Z][X][Y];
	private final byte[][][] overlayRotations = new byte[Z][X][Y];
	private final short[][][] underlayIds = new short[Z][X][Y];

	private final List<Location> locations = new ArrayList<>();

	public Region(int id)
	{
		this(id >> 8 & 255, id & 255);
	}

	public Region(int x, int y)
	{
		this.baseX = x << 6;
		this.baseY = y << 6;
	}

	public void loadTerrain(MapDefinition map)
	{
		Tile[][][] tiles = map.getTiles();
		for (int z = 0; z < Z; z++)
		{
			for (int x = 0; x < X; x++)
			{
				for (int y = 0; y < Y; y++)
				{
					Tile tile = tiles[z][x][y];

					int below = z == 0 ? 0 : tileHeights[z - 1][x][y];
					int height;
					if (tile.height == null)
					{
						height = z == 0 ? HeightCalc.calculate(baseX + x + 0xe3b7b, baseY + y + 0x87cce) : 30;
					}
					else
					{
						height = tile.height == 1 ? 0 : tile.height;
					}
					tileHeights[z][x][y] = below - height * 8;
					overlayIds[z][x][y] = tile.getOverlayId();
					overlayPaths[z][x][y] = tile.getOverlayPath();
					overlayRotations[z][x][y] = tile.getOverlayRotation();

					tileSettings[z][x][y] = tile.getSettings();
					underlayIds[z][x][y] = tile.getUnderlayId();
				}
			}
		}
	}

	public void loadLocations(LocationsDefinition locs)
	{
		for (Location loc : locs.getLocations())
		{
			Location newLoc = new Location(loc.getId(), loc.getType(), loc.getOrientation(),
				new Position(baseX + loc.getPosition().getX(),
					baseY + loc.getPosition().getY(),
					loc.getPosition().getZ()));
			locations.add(newLoc);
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
