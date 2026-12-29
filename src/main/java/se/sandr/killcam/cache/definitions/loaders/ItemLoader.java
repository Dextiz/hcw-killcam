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
public class ItemLoader {
  public ItemDefinition load(byte[] bytes) {
    var def = new ItemDefinition();
    var in = new InputStream(bytes);
    for (int op; (op = in.modelOpcode(200)) != 0; ) {
      if (op >= 100 && op < 110) {
        if (def.countObj == null) {
          def.countObj = new int[10];
          def.countCo = new int[10];
        }
        def.countObj[op - 100] = in.readUnsignedShort();
        def.countCo[op - 100] = in.readUnsignedShort();
      } else if (op >= 35 && op <= 39) in.skipString();
      else if (op >= 4 && op <= 8 || op >= 90 && op <= 95 || op >= 97 && op <= 99) in.skip(2);
      else switch (op) {
        case 23: case 45:
          def.maleModel0 = in.modelId(op != 23);
          def.maleOffset = in.readUnsignedByte();
          break;
        case 25: case 48:
          def.femaleModel0 = in.modelId(op != 25);
          def.femaleOffset = in.readUnsignedByte();
          break;
        case 24: case 46: def.maleModel1 = in.modelId(op != 24); break;
        case 26: case 49: def.femaleModel1 = in.modelId(op != 26); break;
        case 78: case 47: def.maleModel2 = in.modelId(op != 78); break;
        case 79: case 50: def.femaleModel2 = in.modelId(op != 79); break;
        case 40: case 41: def.readPairs(in, op); break;
        case 110: def.resizeX = in.readUnsignedShort(); break;
        case 111: def.resizeY = in.readUnsignedShort(); break;
        case 112: def.resizeZ = in.readUnsignedShort(); break;
        case 113: def.ambient = in.readByte(); break;
        case 114: def.contrast = in.readByte(); break;
        case 11: case 15: case 16: case 65: case 160: case 251: break;
        case 13: case 14: case 27: case 42: case 115: in.skip(1); break;
        case 1: case 75: case 139: case 140: case 148: case 149: in.skip(2); break;
        case 12: case 44: case 51: case 52: case 53: case 54: in.skip(4); break;
        case 3: case 9: in.skipString(); break;
        case 43:
          in.skip(1);
          while (in.readUnsignedByte() != 0) in.skipString();
          break;
        case 161: in.skip(2 * in.readUnsignedShort()); break;
        default: log.warn("Unrecognized opcode {}", op);
      }
    }
    return def;
  }
}
