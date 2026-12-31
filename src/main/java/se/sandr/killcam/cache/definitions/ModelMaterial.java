/*
 * Copyright (c) 2016-2017, Adam <Adam@sigterm.info>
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
package se.sandr.killcam.cache.definitions;

import lombok.extern.slf4j.Slf4j;
import se.sandr.killcam.cache.io.InputStream;

@Slf4j
public class ModelMaterial {
  public int ambient, contrast;
  public short[] colors, replacements, textures, surfaces;

  void readPairs(InputStream in, int op) {
    int count = in.u8();
    if (op == 40) in.readPairs(colors = new short[count], replacements = new short[count]);
    else in.readPairs(textures = new short[count], surfaces = new short[count]);
  }

  public static final class Kit extends ModelMaterial {
    public int[] models;

    public Kit(byte[] bytes) {
      var in = new InputStream(bytes);
      for (int op; (op = in.u8()) != 0; ) {
        if (op == 1) in.u8();
        else if (op == 2 || op == 5) models = in.modelIds(in.u8(), op == 5, null);
        else if (op == 40 || op == 41) readPairs(in, op);
        else if (op >= 60 && op < 70) in.u16();
        else if (op >= 70 && op < 80) in.readInt();
      }
    }
  }

  public static final class Spot extends ModelMaterial {
    public int modelId, animationId = -1, rotation, resizeX = 128, resizeY = 128;

    public Spot(byte[] bytes) {
      var in = new InputStream(bytes);
      for (int op; (op = in.u8()) != 0; ) {
        switch (op) {
          case 1: case 3: modelId = in.modelId(op == 3); break;
          case 2: animationId = in.u16(); break;
          case 4: resizeX = in.u16(); break;
          case 5: resizeY = in.u16(); break;
          case 6: rotation = in.u16(); break;
          case 7: ambient = in.u8(); break;
          case 8: contrast = in.u8(); break;
          case 9: in.skipString(); break;
          case 40: case 41: readPairs(in, op); break;
          case 42: in.readShort(); break;
        }
      }
    }
  }

  public static final class ItemModel extends ModelMaterial {
    public int resizeX = 128, resizeY = 128, resizeZ = 128, offset;
    public final int[] models = {-1, -1, -1};

    public ItemModel(byte[] bytes, boolean female) {
      var in = new InputStream(bytes);
      for (int op; (op = in.modelOpcode(200)) != 0; ) {
        if (op >= 100 && op < 110) in.skip(4);
        else if (op >= 35 && op <= 39) in.skipString();
        else if (op >= 4 && op <= 8 || op >= 90 && op <= 95 || op >= 97 && op <= 99) in.skip(2);
        else switch (op) {
          case 23: case 24: case 78: case 45: case 46: case 47:
          case 25: case 26: case 79: case 48: case 49: case 50:
            boolean wide = op >= 45 && op <= 50;
            boolean forFemale = wide ? op >= 48 : op == 25 || op == 26 || op == 79;
            int slot = wide ? (op - 45) % 3 : op >= 78 ? 2 : (op - 23) % 2;
            int model = in.modelId(wide);
            int shift = slot == 0 ? in.u8() : 0;
            if (female == forFemale) {
              models[slot] = model;
              if (slot == 0) offset = shift;
            }
            break;
          case 40: case 41: readPairs(in, op); break;
          case 110: resizeX = in.u16(); break;
          case 111: resizeY = in.u16(); break;
          case 112: resizeZ = in.u16(); break;
          case 113: ambient = in.readByte(); break;
          case 114: contrast = in.readByte(); break;
          case 11: case 15: case 16: case 65: case 160: case 251: break;
          case 13: case 14: case 27: case 42: case 115: in.skip(1); break;
          case 1: case 75: case 139: case 140: case 148: case 149: in.skip(2); break;
          case 12: case 44: case 51: case 52: case 53: case 54: in.skip(4); break;
          case 3: case 9: in.skipString(); break;
          case 43:
            in.skip(1);
            while (in.u8() != 0) in.skipString();
            break;
          case 161: in.skip(2 * in.u16()); break;
          default: log.warn("Unrecognized opcode {}", op);
        }
      }
    }
  }

  public static final class Scenery extends ModelMaterial {
    public int[] models, types;
    public int scaleX = 128, scaleY = 128, scaleZ = 128;
    public int offsetX, offsetY, offsetZ;
    public boolean contoured;

    public Scenery(byte[] bytes) {
      var in = new InputStream(bytes);
      for (int op; (op = in.modelOpcode(100)) != 0; ) {
        switch (op) {
          case 1: case 5: case 6: case 7:
            int count = in.u8();
            if (count > 0) {
              types = op == 1 || op == 6 ? new int[count] : null;
              models = in.modelIds(count, op >= 6, types);
            }
            break;
          case 21: contoured = true; break;
          case 29: ambient = in.readByte(); break;
          case 39: contrast = in.readByte() * 25; break;
          case 40: case 41: readPairs(in, op); break;
          case 65: scaleX = in.u16(); break;
          case 66: scaleY = in.u16(); break;
          case 67: scaleZ = in.u16(); break;
          case 70: offsetX = in.readShort(); break;
          case 71: offsetY = in.readShort(); break;
          case 72: offsetZ = in.readShort(); break;
          case 81: contoured = in.u8() == 0; break;
          case 64: case 17: case 18: case 22: case 23: case 27: case 62:
          case 73: case 74: case 89: case 90: case 94:
            break;
          case 14: case 15: case 19: case 28: case 69: case 75: case 91: case 95: case 96:
            in.skip(1);
            break;
          case 68: case 82: case 24: case 42: case 61:
            in.skip(2);
            break;
          case 77: case 92: case 97: case 98:
            int width = op >= 97 ? 3 : 2;
            in.skip(4);
            if (op == 92 || op == 98) in.skip(width);
            in.skip((in.u8() + 1) * width);
            break;
          // Sound records revision 220+ include retain byte.
          case 78: in.skip(4); break;
          case 79:
            in.skip(6);
            in.skip(in.u8() * 2);
            break;
          case 93: in.skip(6); break;
          default: log.warn("Unrecognized opcode {}", op);
        }
      }
    }
  }

  public static ModelMaterial npc(int id, byte[] bytes) {
    var def = new ModelMaterial();
    var in = new InputStream(bytes);
    while (true) {
      int op = in.modelOpcode(251);
      switch (op) {
        case 0: return def;
        case 41: def.readPairs(in, op); break;
        case 100: def.ambient = in.readByte(); break;
        case 101: def.contrast = in.readByte(); break;

        case 1: case 60: in.skip(2 * in.u8()); break;
        case 40: case 61: case 62: in.skip(4 * in.u8()); break;
        case 12: in.skip(1); break;
        case 13: case 14: case 15: case 16: case 18: case 42: case 114:
        case 74: case 75: case 76: case 77: case 78: case 79:
        case 95: case 97: case 98: case 103: case 116: case 124: case 126: case 146:
          in.skip(2);
          break;
        case 93: case 99: case 107: case 109: case 111: case 122: case 123:
        case 129: case 130: case 145: case 147:
          break;
        case 102:
          for (int icons = Integer.bitCount(in.u8()); icons > 0; icons--) {
            in.readBigSmart2();
            in.readUnsignedShortSmart();
          }
          break;
        case 106: case 118:
          in.skip(op == 118 ? 6 : 4);
          in.skip(2 * (1 + in.u8()));
          break;
        case 17: case 115: case 117: in.skip(8); break;
        default:
          throw new IllegalArgumentException("NPC " + id + " opcode " + op);
      }
    }
  }
}
