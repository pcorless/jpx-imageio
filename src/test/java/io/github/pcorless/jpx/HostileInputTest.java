/*
 * Copyright 2026 Patrick Corless
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Provenance: ORIGINAL.
 */
package io.github.pcorless.jpx;

import io.github.pcorless.jpx.codestream.Codestream;
import io.github.pcorless.jpx.codestream.CodestreamReader;
import io.github.pcorless.jpx.tier2.PacketBitWriter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Small streams that asked for far more memory or time than their declared size explains (GH-6,
 * DECISIONS.md D-26). Each one is built here; before the fix each ran out of a 1 GB heap or took
 * minutes. They must now decode or fail with a JpxException, quickly.
 */
public class HostileInputTest {

    private static final Duration QUICK = Duration.ofSeconds(20);

    /** A codestream builder: just enough marker segments for these streams. */
    static final class Cs {
        private final ByteArrayOutputStream o = new ByteArrayOutputStream();

        Cs u8(int v) {
            o.write(v);
            return this;
        }

        Cs u16(int v) {
            o.write(v >> 8);
            o.write(v);
            return this;
        }

        Cs u32(long v) {
            return u16((int) (v >>> 16)).u16((int) v);
        }

        Cs bytes(byte[] b) {
            o.write(b, 0, b.length);
            return this;
        }

        byte[] get() {
            return o.toByteArray();
        }

        /** SOC + SIZ: the image at (off, off), size w x h, tiles tw x th from the origin. */
        Cs siz(int off, int w, int h, int tw, int th, int[] dx, int[] dy) {
            int c = dx.length;
            u16(0xFF4F);
            u16(0xFF51).u16(38 + 3 * c).u16(0).u32(off + w).u32(off + h).u32(off).u32(off)
                    .u32(tw).u32(th).u32(0).u32(0).u16(c);
            for (int i = 0; i < c; i++) u8(7).u8(dx[i]).u8(dy[i]);
            return this;
        }

        /** COD, reversible; precincts one byte per resolution, or null for the default. */
        Cs cod(int progression, int layers, int levels, int style, byte[] precincts) {
            u16(0xFF52).u16(12 + (precincts != null ? precincts.length : 0)).u8(precincts != null ? 1 : 0)
                    .u8(progression).u16(layers).u8(0).u8(levels).u8(4).u8(4).u8(style).u8(1);
            if (precincts != null) bytes(precincts);
            return this;
        }

        /** QCD, no quantisation: exponent 8 and 2 guard bits for every band. */
        Cs qcd(int bands) {
            u16(0xFF5C).u16(3 + bands).u8(2 << 5);
            for (int i = 0; i < bands; i++) u8(8 << 3);
            return this;
        }

        Cs sot(int tile, long psot) {
            return u16(0xFF90).u16(10).u16(tile).u32(psot).u8(0).u8(1);
        }

        /** One tile-part holding {@code data}, then EOC. */
        byte[] tilePart(byte[] data) {
            return sot(0, 14 + data.length).u16(0xFF93).bytes(data).u16(0xFFD9).get();
        }
    }

    static int[] fill(int n, int v) {
        int[] a = new int[n];
        Arrays.fill(a, v);
        return a;
    }

    static Jpeg2000Image decode(byte[] b) throws JpxException {
        return Jpeg2000Decoder.decodeImage(Jpeg2000Headers.read(b, 0, b.length),
                new Jpeg2000Decoder.Options().threads(Jpeg2000Threads.NONE));
    }

    /** 16384 components and many empty tile-parts (Psot 12). */
    static byte[] manyTilePartsManyComponents(int tiles) {
        Cs c = new Cs().siz(0, tiles, 1, 1, 1, fill(16384, 1), fill(16384, 1)).cod(0, 1, 0, 0, null).qcd(1);
        for (int t = 0; t < tiles; t++) c.sot(t, 12);
        return c.u16(0xFFD9).get();
    }

    @Test
    @DisplayName("tile-parts share the main-header coding: no per-component copy per tile")
    public void tilePartsShareCoding() throws Exception {
        // was 16384 x ~1.1 KB copied per SOT: 2000 tile-parts needed ~38 GB
        byte[] b = manyTilePartsManyComponents(2000);
        Codestream cs = assertTimeoutPreemptively(QUICK, () -> CodestreamReader.read(b, 0, b.length));
        assertSame(cs.coding(0), cs.coding(1999));
        assertEquals(0, Jpeg2000Headers.read(b, 0, b.length).maxReduce());
        JpxException e = assertThrows(JpxException.class, () -> decode(b));
        assertTrue(e.isUnsupported(), e.getMessage());
    }

    @Test
    @DisplayName("a tile-part header that changes the coding gets the tile its own copy")
    public void tileCodingCopiedOnWrite() throws Exception {
        Cs c = new Cs().siz(0, 2, 1, 1, 1, fill(1, 1), fill(1, 1)).cod(0, 1, 0, 0, null).qcd(1);
        c.sot(0, 12);
        // tile 1: a COD with 1 decomposition level and 3 layers
        c.u16(0xFF90).u16(10).u16(1).u32(14 + 14).u8(0).u8(1);
        c.u16(0xFF52).u16(12).u8(0).u8(0).u16(3).u8(0).u8(1).u8(4).u8(4).u8(0).u8(1);
        c.u16(0xFF93);
        byte[] b = c.u16(0xFFD9).get();
        Codestream cs = CodestreamReader.read(b, 0, b.length);
        assertNotSame(cs.coding(0), cs.coding(1));
        assertEquals(1, cs.coding(0).numLayers);
        assertEquals(1, cs.coding(0).components[0].numResolutions);
        assertEquals(3, cs.coding(1).numLayers);
        assertEquals(2, cs.coding(1).components[0].numResolutions);
    }

    @Test
    @DisplayName("65535 layers x 4000 components: packets are bounded by the tile's bytes")
    public void packetTableBoundedByBytes() {
        // was a 2^28-entry include table plus 4 ints per packet before any data was read
        Cs c = new Cs().siz(0, 1, 1, 1, 1, fill(4000, 1), fill(4000, 1)).cod(0, 65535, 0, 0, null).qcd(1);
        byte[] b = c.tilePart(new byte[0]);
        Jpeg2000Image im = assertTimeoutPreemptively(QUICK, () -> decode(b));
        assertEquals(4000, im.components.length);
    }

    @Test
    @DisplayName("every component subsampled out of the tile: no loop over layers x resolutions x components")
    public void emptyComponentsDoNotLoop() {
        // was 65535 x 33 x 16384 empty iterations per tile, ~100 s
        Cs c = new Cs().siz(1, 1, 1, 2, 2, fill(16384, 255), fill(16384, 255)).cod(0, 65535, 32, 0, null)
                .qcd(1 + 3 * 32);
        byte[] b = c.tilePart(new byte[0]);
        assertTimeoutPreemptively(QUICK, () -> decode(b));
    }

    @Test
    @DisplayName("one-sample precincts and code-blocks over a large tile hit the work limit before allocating")
    public void tinyPrecinctsHitWorkLimit() {
        // RPCL with 1x1 precincts: a 2048 x 2048 tile built 8 million precincts and code-blocks
        Cs c = new Cs().siz(0, 2048, 2048, 2048, 2048, fill(1, 1), fill(1, 1)).cod(2, 1, 0, 0, new byte[]{0})
                .qcd(1);
        byte[] b = c.tilePart(new byte[0]);
        JpxException e = assertTimeoutPreemptively(QUICK, () -> assertThrows(JpxException.class, () -> decode(b)));
        assertTrue(e.isUnsupported(), e.getMessage());

        // the same at 64 x 64 is small enough to decode
        byte[] small = new Cs().siz(0, 64, 64, 64, 64, fill(1, 1), fill(1, 1)).cod(2, 1, 0, 0, new byte[]{0})
                .qcd(1).tilePart(new byte[0]);
        assertTimeoutPreemptively(QUICK, () -> decode(small));
    }

    /** One 64 x 64 code-block, TERMALL: each layer adds 164 one-pass segments of length 0. */
    static byte[] passesPerLayer(int layers) {
        Cs c = new Cs().siz(0, 64, 64, 64, 64, fill(1, 1), fill(1, 1)).cod(0, layers, 0, 0x04, null).qcd(1);
        ByteArrayOutputStream packets = new ByteArrayOutputStream();
        PacketBitWriter w = new PacketBitWriter();
        for (int l = 0; l < layers; l++) {
            w.init();
            w.putBit(1); // packet present
            w.putBit(1); // layer 0: inclusion tag tree 0; later layers: included
            if (l == 0) w.putBit(1); // zero bit-planes: 1
            w.write(0b1111, 4); // number of passes: 37 + 127 = 164
            w.write(31, 5);
            w.write(127, 7);
            w.putBit(0); // no extra length bits
            for (int s = 0; s < 164; s++) w.write(0, 3); // segment lengths 0
            w.flush();
            packets.write(w.bytes(), 0, w.numBytes());
        }
        return c.tilePart(packets.toByteArray());
    }

    @Test
    @DisplayName("a code-block with more coding passes than any bit-planes allow is refused")
    public void codingPassesCapped() {
        // was unbounded, with segment arrays growing 10 at a time: 512 KB took 80 s
        assertTimeoutPreemptively(QUICK, () -> decode(passesPerLayer(5))); // 820 passes: allowed
        JpxException e = assertThrows(JpxException.class, () -> decode(passesPerLayer(6))); // 984
        assertTrue(e.getMessage().contains("coding passes"), e.getMessage());
        assertTimeoutPreemptively(QUICK, () -> assertThrows(JpxException.class, () -> decode(passesPerLayer(8000))));
    }

    /** A JP2 file whose one-component image a 255-column palette expands to 255 channels. */
    static byte[] palette255(int size) {
        byte[] cs = new Cs().siz(0, size, size, size, size, fill(1, 1), fill(1, 1)).cod(0, 1, 0, 0, null).qcd(1)
                .tilePart(new byte[0]);
        Cs pclr = new Cs().u16(1).u8(255);
        for (int i = 0; i < 255; i++) pclr.u8(7);
        for (int i = 0; i < 255; i++) pclr.u8(i);
        Cs cmap = new Cs();
        for (int i = 0; i < 255; i++) cmap.u16(0).u8(1).u8(i);
        Cs jp2h = new Cs();
        box(jp2h, "ihdr", new Cs().u32(size).u32(size).u16(1).u8(7).u8(7).u8(0).u8(0).get());
        box(jp2h, "colr", new Cs().u8(1).u8(0).u8(0).u32(16).get());
        box(jp2h, "pclr", pclr.get());
        box(jp2h, "cmap", cmap.get());
        Cs f = new Cs().u32(12).bytes("jP  ".getBytes()).u32(0x0d0a870aL);
        box(f, "ftyp", new Cs().bytes("jp2 ".getBytes()).u32(0).bytes("jp2 ".getBytes()).get());
        box(f, "jp2h", jp2h.get());
        box(f, "jp2c", cs);
        return f.get();
    }

    static void box(Cs out, String type, byte[] body) {
        out.u32(8 + body.length).bytes(type.getBytes()).bytes(body);
    }

    @Test
    @DisplayName("palette output counts against the sample limit before it is allocated")
    public void paletteOutputLimited() throws Exception {
        // was 4096 x 4096 x 255 ints (17 GB) allocated after the limit had been checked
        JpxException e = assertThrows(JpxException.class, () -> decode(palette255(4096)));
        assertTrue(e.isUnsupported(), e.getMessage());
        assertTrue(e.getMessage().contains("palette"), e.getMessage());
        assertEquals(255, decode(palette255(16)).components.length);
    }
}
