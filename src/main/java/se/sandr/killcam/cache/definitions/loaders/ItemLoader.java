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

package se.sandr.killcam.cache.definitions.loaders;

import lombok.extern.slf4j.Slf4j;
import se.sandr.killcam.cache.definitions.ItemDefinition;
import se.sandr.killcam.cache.io.InputStream;

@Slf4j
public class ItemLoader
{
	public ItemDefinition load(int id, byte[] bytes)
	{
		ItemDefinition def = new ItemDefinition(id);
		InputStream in = new InputStream(bytes);
		for (int op; (op = in.readUnsignedByte()) != 0;)
		{
			decode(op, def, in);
		}
		return def;
	}

	private void decode(int op, ItemDefinition def, InputStream in)
	{
		if (op >= 100 && op < 110)
		{
			if (def.countObj == null)
			{
				def.countObj = new int[10];
				def.countCo = new int[10];
			}
			def.countObj[op - 100] = in.readUnsignedShort();
			def.countCo[op - 100] = in.readUnsignedShort();
			return;
		}

		switch (op)
		{
			case 23: case 45:
				def.maleModel0 = op == 23 ? in.readUnsignedShort() : in.readInt();
				def.maleOffset = in.readUnsignedByte();
				break;
			case 25: case 48:
				def.femaleModel0 = op == 25 ? in.readUnsignedShort() : in.readInt();
				def.femaleOffset = in.readUnsignedByte();
				break;
			case 24: def.maleModel1 = in.readUnsignedShort(); break;
			case 26: def.femaleModel1 = in.readUnsignedShort(); break;
			case 78: def.maleModel2 = in.readUnsignedShort(); break;
			case 79: def.femaleModel2 = in.readUnsignedShort(); break;
			case 46: def.maleModel1 = in.readInt(); break;
			case 47: def.maleModel2 = in.readInt(); break;
			case 49: def.femaleModel1 = in.readInt(); break;
			case 50: def.femaleModel2 = in.readInt(); break;
			case 40: case 41:
				int count = in.readUnsignedByte();
				short[] from = new short[count], to = new short[count];
				for (int i = 0; i < count; i++)
				{
					from[i] = in.readShort();
					to[i] = in.readShort();
				}
				if (op == 40)
				{
					def.colorFind = from;
					def.colorReplace = to;
				}
				else
				{
					def.textureFind = from;
					def.textureReplace = to;
				}
				break;
			case 110: def.resizeX = in.readUnsignedShort(); break;
			case 111: def.resizeY = in.readUnsignedShort(); break;
			case 112: def.resizeZ = in.readUnsignedShort(); break;
			case 113: def.ambient = in.readByte(); break;
			case 114: def.contrast = in.readByte(); break;

			// Consume unused properties without retaining their values.
			case 11: case 15: case 16: case 65: case 160: case 251:
				break;
			case 13: case 14: case 27: case 42: case 115:
				in.skip(1);
				break;
			case 1: case 4: case 5: case 6: case 7: case 8: case 75:
			case 90: case 91: case 92: case 93: case 94: case 95:
			case 97: case 98: case 99: case 139: case 140: case 148: case 149:
				in.skip(2);
				break;
			case 12: case 44: case 51: case 52: case 53: case 54:
				in.skip(4);
				break;
			case 2: case 3: case 9:
			case 30: case 31: case 32: case 33: case 34:
			case 35: case 36: case 37: case 38: case 39:
				in.readString();
				break;
			case 43:
				in.skip(1);
				while (in.readUnsignedByte() != 0)
				{
					in.readString();
				}
				break;
			case 161: in.skip(2 * in.readUnsignedShort()); break;
			case 200: case 201: case 202:
				in.skipOp(op - 200);
				break;
			case 249: in.skipParams(); break;
			default: log.warn("Unrecognized opcode {}", op);
		}
	}
}
