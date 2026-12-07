# About This Release
jpx-imageio 0.2.0 adds a basic JPEG 2000 encoder and an ImageIO writer, and hardens the decoder against crafted streams that ask for unbounded memory or time. It still has no runtime dependencies, needs Java 11, and is licensed Apache 2.0, with portions derived from OpenJPEG 2.5.4 (BSD-2; see `NOTICE`).

The writer is deliberately basic and was written to put JPEG 2000 back into PDFs (`JPXDecode`): 8-bit grey or RGB, one tile, one layer, written as a JP2 file or a raw codestream. It's lossless by default. With OpenJPEG's defaults its output matches `opj_compress` 2.5.4 byte for byte, apart from the `COM` marker. A quality below 1 makes it lossy.

```xml
<dependency>
    <groupId>com.github.pcorless</groupId>
    <artifactId>jpx-imageio</artifactId>
    <version>0.2.0</version>
</dependency>
```

```java
ImageIO.write(image, "jp2", new File("out.jp2"));   // JP2 file, lossless
ImageIO.write(image, "j2k", new File("out.j2k"));   // raw codestream
```

## Encoder and ImageIO Writer
* `ImageIO.write` with `jp2` or `jpeg2000` writes a JP2 file; `j2k` writes a raw codestream (suffixes `jp2`, `j2k`, `j2c`; MIME type `image/jp2`)
* Lossless by default (5/3 wavelet, RCT); `MODE_EXPLICIT` with a quality below 1 is lossy (9/7, ICT). The quality sets the quantiser step; there is no rate control. PSNR and bits per pixel by quality are in `docs/IMAGEIO-WRITER-CONTRACT.md`
* JP2 files record the colour space: enumerated sRGB or greyscale, or the image's own ICC profile when it is a grey TRC or RGB matrix/TRC one. Other colour spaces are refused for JP2; J2K writes their components as they are
* Indexed images are written as grey or RGB. Alpha is left out with a warning. 16-bit, CMYK and premultiplied alpha are refused with an `IIOException`
* `Jpeg2000ImageWriteParam`: `setFormat` (JP2 or J2K), `setLevels`, `setThreads`, `setMaxSamples`; source region, subsampling and source bands are honoured
* Progress and warning listeners, and `abort()` between code-blocks
* Multithreaded on the decoder's thread pool. On 8 threads it encodes about 39 MP/s lossless and 90 MP/s at quality 0.8; single-threaded it runs at about the speed of `opj_compress`. Output is the same at any thread count
* Standalone API: `Jpeg2000Encoder.encode(...)` / `Jpeg2000Encoder.Options`
* The writer applies the reader's sample limit (2^28 by default) before it reads a row
* Checked against OpenJPEG 2.5.4: 189 written files (21 images at 9 qualities) decode the same in `opj_decompress` and in this decoder, as J2K and as JP2

## Decoder Hardening
* Each crafted stream in `HostileInputTest` used to run out of a 1 GB heap or take up to 98 s; each now decodes or is refused in under 0.4 s and 250 MB (`docs/DECISIONS.md` D-26)
* Tile-parts no longer copy the per-component coding defaults. A tile gets its own copy only when its tile-part header changes them
* A tile's packets are capped at its header bytes, the progression loops skip components and resolutions with no precincts, and a code-block's coding passes are capped at 877, the most a valid stream can have
* Tile and packet bookkeeping is limited to 2^22 steps plus one per output sample. The limit follows the existing sample limit, so there is no new setting; the corpus at its densest uses 1/25 of it
* A palette's expanded output now counts against the sample limit in `Jpeg2000Decoder.decodeImage`, not only in the ImageIO reader
* Streams over these limits fail with a `JpxException` whose `isUnsupported()` is true. All 3,744 corpus streams decode exactly as before

## API Notes
* New: `Jp2ImageWriterSpi`, `Jpeg2000ImageWriterSpi`, `Jpeg2000ImageWriter`, `Jpeg2000ImageWriteParam`, `Jpeg2000Encoder`, `jp2.Jp2Writer`; `module-info` provides both writer SPIs
* `Codestream.Tile.coding` is no longer `final`. It starts out as the main header's `TileCoding`, shared between tiles, until a tile-part header changes it, so callers should treat it as read-only

## Build & Bundle
* CI runs on pull requests and on pushes to `main`

**Full Changelog**: https://github.com/pcorless/jpx-imageio/compare/v0.1.0...v0.2.0
