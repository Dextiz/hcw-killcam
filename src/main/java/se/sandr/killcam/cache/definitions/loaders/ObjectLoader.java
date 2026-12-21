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
import se.sandr.killcam.cache.definitions.ObjectDefinition;
import se.sandr.killcam.cache.io.InputStream;

@Slf4j
public class ObjectLoader {
  public ObjectDefinition load(int id, byte[] bytes) {
    ObjectDefinition def = new ObjectDefinition();
    def.setId(id);
    InputStream in = new InputStream(bytes);
    for (int op; (op = in.readUnsignedByte()) != 0; ) {
      switch (op) {
        case 1: case 5: case 6: case 7:
          readModels(def, in, op);
          break;
        case 14: def.setSizeX(in.readUnsignedByte()); break;
        case 15: def.setSizeY(in.readUnsignedByte()); break;
        case 21: def.setContouredGround(0); break;
        case 29: def.setAmbient(in.readByte()); break;
        case 39: def.setContrast(in.readByte() * 25); break;
        case 40: case 41:
          int count = in.readUnsignedByte();
          short[] from = new short[count], to = new short[count];
          for (int i = 0; i < count; i++) {
            from[i] = in.readShort();
            to[i] = in.readShort();
          }
          if (op == 40) {
            def.setRecolorToFind(from);
            def.setRecolorToReplace(to);
          } else {
            def.setRetextureToFind(from);
            def.setTextureToReplace(to);
          }
          break;
        case 64: def.setShadow(false); break;
        case 65: def.setModelSizeX(in.readUnsignedShort()); break;
        case 66: def.setModelSizeHeight(in.readUnsignedShort()); break;
        case 67: def.setModelSizeY(in.readUnsignedShort()); break;
        // Translations are signed, unlike model IDs and scale factors.
        case 70: def.setOffsetX(in.readShort()); break;
        case 71: def.setOffsetHeight(in.readShort()); break;
        case 72: def.setOffsetY(in.readShort()); break;
        case 81: def.setContouredGround(in.readUnsignedByte() * 256); break;
        default: skipAttribute(in, op);
      }
    }
    return def;
  }

  private static void readModels(ObjectDefinition def, InputStream in, int op) {
    int count = in.readUnsignedByte();
    if (count == 0) return;
    int[] models = new int[count];
    int[] types = op == 1 || op == 6 ? new int[count] : null;
    for (int i = 0; i < count; i++) {
      models[i] = op >= 6 ? in.readInt() : in.readUnsignedShort();
      if (types != null) types[i] = in.readUnsignedByte();
    }
    def.setObjectModels(models);
    def.setObjectTypes(types);
  }

  // Consume non-rendering attributes without building interaction, audio or variant tables.
  private static void skipAttribute(InputStream in, int op) {
    switch (op) {
      case 17: case 18: case 22: case 23: case 27: case 62:
      case 73: case 74: case 89: case 90: case 94:
        break;
      case 19: case 28: case 69: case 75: case 91: case 95: case 96:
        in.skip(1);
        break;
      case 24: case 42: case 61: case 68: case 82:
        in.skip(2);
        break;
      case 2: case 30: case 31: case 32: case 33: case 34:
        in.readString();
        break;
      case 77: case 92: case 97: case 98:
        int width = op >= 97 ? 3 : 2;
        in.skip(4); // varbit and varp
        if (op == 92 || op == 98) in.skip(width); // fallback
        in.skip((in.readUnsignedByte() + 1) * width);
        break;
      // Current (revision 220+) sound records include the retain byte.
      case 78: in.skip(4); break;
      case 79:
        in.skip(6);
        in.skip(in.readUnsignedByte() * 2);
        break;
      case 93: in.skip(6); break;
      case 100: case 101: case 102:
        in.skipOp(op - 100);
        break;
      case 249: in.skipParams(); break;
      default: log.warn("Unrecognized opcode {}", op);
    }
  }
}
