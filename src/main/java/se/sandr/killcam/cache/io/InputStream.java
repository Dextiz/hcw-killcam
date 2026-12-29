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
package se.sandr.killcam.cache.io;

import java.nio.ByteBuffer;
import java.nio.charset.Charset;

public final class InputStream {
  private static final Charset CP1252 = Charset.forName("windows-1252");

  private final ByteBuffer buffer;

  public InputStream(byte[] buffer) {
    this.buffer = ByteBuffer.wrap(buffer);
  }

  public void skip(int length) {
    buffer.position(buffer.position() + length);
  }

  public byte readByte() {
    return buffer.get();
  }

  public int readUnsignedByte() {
    return buffer.get() & 255;
  }

  public int readUnsignedShort() {
    return buffer.getShort() & 0xFFFF;
  }

  public short readShort() {
    return buffer.getShort();
  }

  public void readPairs(short[] find, short[] replace) {
    for (int i = 0; i < find.length; i++) {
      find[i] = readShort();
      replace[i] = readShort();
    }
  }

  public int readUnsigned24BitInt() {
    return readUnsignedByte() << 16 | readUnsignedShort();
  }

  public int readInt() {
    return buffer.getInt();
  }

  public byte peek() {
    return buffer.get(buffer.position());
  }

  public int readBigSmart2() {
    if (peek() < 0) {
      return readInt() & Integer.MAX_VALUE;
    }
    int value = readUnsignedShort();
    return value == 32767 ? -1 : value;
  }

  public int modelId(boolean wide) {
    return wide ? readInt() : readUnsignedShort();
  }

  public int[] modelIds(int count, boolean wide, int[] types) {
    int[] models = new int[count];
    for (int i = 0; i < count; i++) {
      models[i] = modelId(wide);
      if (types != null) types[i] = readUnsignedByte();
    }
    return models;
  }

  public int readUnsignedShortSmart() {
    return peek() >= 0 ? readUnsignedByte() : readUnsignedShort() - 0x8000;
  }

  public int readUnsignedIntSmartShortCompat() {
    int total = 0, part;
    do {
      part = readUnsignedShortSmart();
      total += part;
    } while (part == 32767);
    return total;
  }

  public void skipString() {
    while (buffer.get() != 0) {
    }
  }

  public String readString2() {
    if (readByte() != 0) throw new IllegalStateException("Invalid jstr2");
    int start = buffer.position();
    skipString();
    return new String(buffer.array(), start, buffer.position() - start - 1, CP1252)
        .replace('\uFFFD', '?');
  }

  public void skipOp(int kind) {
    skip(kind == 0 ? 2 : kind == 1 ? 13 : 15);
    skipString();
  }

  // Object, NPC and item records share names, actions, parameters and a three-op action extension.
  public int modelOpcode(int firstExtension) {
    while (true) {
      int code = readUnsignedByte();
      if (code == 2 || code >= 30 && code <= 34) skipString();
      else if (code == 249) skipParams();
      else if (code >= firstExtension && code < firstExtension + 3) skipOp(code - firstExtension);
      else return code;
    }
  }

  public void skipParams() {
    for (int left = readUnsignedByte(); left > 0; left--) {
      int type = readUnsignedByte();
      skip(3);
      if (type == 1) skipString();
      else skip(type == 2 ? 8 : 4);
    }
  }
}
