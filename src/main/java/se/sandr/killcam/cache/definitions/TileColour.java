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

import lombok.Getter;

@Getter
abstract class TileColour
{
	private int hue, saturation, lightness, hueMultiplier;

	// Overlays use an unweighted hue. Underlays weight the hue for blending adjacent tiles.
	final void calculate(int rgb, boolean weighted)
	{
		double r = (rgb >> 16 & 255) / 256.0;
		double g = (rgb >> 8 & 255) / 256.0;
		double b = (rgb & 255) / 256.0;
		double min = Math.min(r, Math.min(g, b));
		double max = Math.max(r, Math.max(g, b));
		double range = max - min;
		double l = (min + max) / 2;
		double h = 0, s = 0;
		if (range != 0)
		{
			s = range / (l < 0.5 ? max + min : 2 - max - min);
			if (max == r) h = (g - b) / range;
			else if (max == g) h = 2 + (b - r) / range;
			else h = 4 + (r - g) / range;
			h /= 6;
		}

		saturation = Math.min(255, (int) (s * 256));
		lightness = (int) (l * 256);
		hueMultiplier = weighted ? Math.max(1, (int) (s * Math.min(l, 1 - l) * 512)) : 256;
		hue = (int) (hueMultiplier * h);
	}
}
