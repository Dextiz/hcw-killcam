/*
 * Copyright (c) 2017, Adam <Adam@sigterm.info>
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
package se.sandr.killcam.cache.definitions.loaders;

import se.sandr.killcam.cache.definitions.SpotAnimDefinition;
import se.sandr.killcam.cache.io.InputStream;

public class SpotAnimLoader
{
	public SpotAnimDefinition load(int id, byte[] data)
	{
		InputStream in = new InputStream(data);
		SpotAnimDefinition def = new SpotAnimDefinition();
		def.id = id;
		for (int op; (op = in.readUnsignedByte()) != 0;)
		{
			switch (op)
			{
				case 1: def.modelId = in.readUnsignedShort(); break;
				case 2: def.animationId = in.readUnsignedShort(); break;
				case 3: def.modelId = in.readInt(); break;
				case 4: def.resizeX = in.readUnsignedShort(); break;
				case 5: def.resizeY = in.readUnsignedShort(); break;
				case 6: def.rotaton = in.readUnsignedShort(); break;
				case 7: def.ambient = in.readUnsignedByte(); break;
				case 8: def.contrast = in.readUnsignedByte(); break;
				case 9: in.readString(); break;
				case 40:
				case 41:
					int count = in.readUnsignedByte();
					if (op == 40) KitLoader.readPairs(in, def.recolorToFind = new short[count], def.recolorToReplace = new short[count]);
					else KitLoader.readPairs(in, def.textureToFind = new short[count], def.textureToReplace = new short[count]);
					break;
				case 42: in.readShort(); break;
			}
		}
		return def;
	}
}
