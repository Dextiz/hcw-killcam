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

import se.sandr.killcam.cache.definitions.NpcDefinition;
import se.sandr.killcam.cache.io.InputStream;

public final class NpcLoader
{
    private boolean modernIcons = true;

    public void configureForRevision(int archiveRevision)
    {
        modernIcons = archiveRevision >= 1493;
    }

    public NpcDefinition load(int id, byte[] bytes)
    {
        NpcDefinition def = new NpcDefinition();
        InputStream in = new InputStream(bytes);
        while (true)
        {
            int op = in.readUnsignedByte();
            switch (op)
            {
                case 0: return def;
                case 13: def.standingAnimation = in.readUnsignedShort(); break;
                case 14: case 17:
                    def.walkingAnimation = in.readUnsignedShort();
                    if (op == 17) in.skip(6); // directional variants
                    break;
                case 114: case 115:
                    def.runAnimation = in.readUnsignedShort();
                    if (op == 115) in.skip(6);
                    break;
                case 41:
                    int count = in.readUnsignedByte();
                    def.retextureToFind = new short[count];
                    def.retextureToReplace = new short[count];
                    for (int i = 0; i < count; i++)
                    {
                        def.retextureToFind[i] = (short) in.readUnsignedShort();
                        def.retextureToReplace[i] = (short) in.readUnsignedShort();
                    }
                    break;
                case 100: def.ambient = in.readByte(); break;
                case 101: def.contrast = in.readByte(); break;

                // Skip attributes supplied by the client or unused by playback.
                case 1: case 60: in.skip(2 * in.readUnsignedByte()); break;
                case 40: case 61: case 62: in.skip(4 * in.readUnsignedByte()); break;
                case 2: case 30: case 31: case 32: case 33: case 34: in.readString(); break;
                case 12: in.skip(1); break;
                case 15: case 16: case 18: case 42:
                case 74: case 75: case 76: case 77: case 78: case 79:
                case 95: case 97: case 98: case 103: case 116: case 124: case 126: case 146:
                    in.skip(2);
                    break;
                case 93: case 99: case 107: case 109: case 111: case 122: case 123:
                case 129: case 130: case 145: case 147:
                    break; // flags
                case 102:
                    if (!modernIcons)
                    {
                        in.skip(2);
                        break;
                    }
                    for (int icons = Integer.bitCount(in.readUnsignedByte()); icons > 0; icons--)
                    {
                        in.readBigSmart2();
                        in.readUnsignedShortSmartMinusOne();
                    }
                    break;
                case 106: case 118:
                    in.skip(op == 118 ? 6 : 4); // varbit, varp and optional fallback
                    in.skip(2 * (1 + in.readUnsignedByte()));
                    break;
                case 117: in.skip(8); break;
                case 249: in.skipParams(); break;
                case 251: case 252: case 253:
                    in.skipOp(op - 251);
                    break;
                default:
                    // SceneModels falls back to NPCComposition on unsupported cache formats.
                    throw new IllegalArgumentException("NPC " + id + " opcode " + op);
            }
        }
    }
}
