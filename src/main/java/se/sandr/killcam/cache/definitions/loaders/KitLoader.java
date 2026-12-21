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

import se.sandr.killcam.cache.definitions.KitDefinition;
import se.sandr.killcam.cache.io.InputStream;

public class KitLoader
{
	public KitDefinition load(int id, byte[] data)
	{
		InputStream in = new InputStream(data);
		KitDefinition def = new KitDefinition(id);
		for (int op; (op = in.readUnsignedByte()) != 0;)
		{
			if (op == 1) in.readUnsignedByte();
			else if (op == 2 || op == 5)
			{
				def.models = new int[in.readUnsignedByte()];
				for (int i = 0; i < def.models.length; i++)
					def.models[i] = op == 2 ? in.readUnsignedShort() : in.readInt();
			}
			else if (op == 40 || op == 41)
			{
				int count = in.readUnsignedByte();
				if (op == 40) readPairs(in, def.recolorToFind = new short[count], def.recolorToReplace = new short[count]);
				else readPairs(in, def.retextureToFind = new short[count], def.retextureToReplace = new short[count]);
			}
			else if (op >= 60 && op < 70) in.readUnsignedShort();
			else if (op >= 70 && op < 80) in.readInt();
		}
		return def;
	}

	static void readPairs(InputStream in, short[] find, short[] replace)
	{
		for (int i = 0; i < find.length; i++)
		{
			find[i] = in.readShort();
			replace[i] = in.readShort();
		}
	}
}
