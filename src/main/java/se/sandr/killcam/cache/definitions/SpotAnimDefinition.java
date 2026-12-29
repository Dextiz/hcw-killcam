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
package se.sandr.killcam.cache.definitions;

import se.sandr.killcam.cache.io.InputStream;

public final class SpotAnimDefinition extends ModelMaterial {
  public int modelId, animationId = -1, rotation, resizeX = 128, resizeY = 128;

  public SpotAnimDefinition(byte[] bytes) {
    var in = new InputStream(bytes);
    for (int op; (op = in.readUnsignedByte()) != 0; ) {
      switch (op) {
        case 1: case 3: modelId = in.modelId(op == 3); break;
        case 2: animationId = in.readUnsignedShort(); break;
        case 4: resizeX = in.readUnsignedShort(); break;
        case 5: resizeY = in.readUnsignedShort(); break;
        case 6: rotation = in.readUnsignedShort(); break;
        case 7: ambient = in.readUnsignedByte(); break;
        case 8: contrast = in.readUnsignedByte(); break;
        case 9: in.skipString(); break;
        case 40: case 41: readPairs(in, op); break;
        case 42: in.readShort(); break;
      }
    }
  }
}
