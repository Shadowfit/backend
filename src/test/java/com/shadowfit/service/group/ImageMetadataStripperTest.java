package com.shadowfit.service.group;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("피드 사진 메타데이터 제거 — 촬영 위치 등은 지우고 픽셀·회전·색은 그대로")
class ImageMetadataStripperTest {

    private static final String LOCATION_MARK = "MARK-GPS-37.5665N-126.9780E";

    // ── 도우미 ────────────────────────────────────────────────────────────

    static BufferedImage sample() {
        BufferedImage img = new BufferedImage(8, 6, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 6; y++) {
            for (int x = 0; x < 8; x++) {
                img.setRGB(x, y, (x * 30) << 16 | (y * 40) << 8 | 0x55);
            }
        }
        return img;
    }

    static byte[] encode(BufferedImage img, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThat(ImageIO.write(img, format, out)).isTrue();
        return out.toByteArray();
    }

    /** 스캔마다 압축 데이터가 충분히 나오도록 만든 잡음 이미지 */
    static BufferedImage noise() {
        BufferedImage img = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        java.util.Random random = new java.util.Random(7);
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                img.setRGB(x, y, random.nextInt(0x1000000));
            }
        }
        return img;
    }

    static byte[] encodeProgressive(BufferedImage img) throws IOException {
        javax.imageio.ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (var ios = ImageIO.createImageOutputStream(out)) {
            var param = writer.getDefaultWriteParam();
            param.setProgressiveMode(javax.imageio.ImageWriteParam.MODE_DEFAULT);
            writer.setOutput(ios);
            writer.write(null, new javax.imageio.IIOImage(img, null, null), param);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    /** n 번째 SOS(FF DA) 의 위치. 압축 데이터 안의 FF 뒤에는 늘 00 이 오므로 바이트 검색으로 충분하다 */
    static int nthSos(byte[] jpeg, int n) {
        for (int i = 0; i + 1 < jpeg.length; i++) {
            if (jpeg[i] == (byte) 0xFF && jpeg[i + 1] == (byte) 0xDA && --n == 0) {
                return i;
            }
        }
        return -1;
    }

    /** 회전값 + 설명(위치 대신 비밀 문자열)이 든 EXIF APP1 — 빅엔디안 TIFF, IFD0 항목 2개 */
    static byte[] exifApp1(int orientation, String secret) {
        byte[] s = (secret + "\0").getBytes(StandardCharsets.ISO_8859_1);
        ByteArrayOutputStream tiff = new ByteArrayOutputStream();
        writeBytes(tiff, 'M', 'M', 0x00, 0x2A, 0, 0, 0, 8);              // 머리, IFD0 = 8
        writeBytes(tiff, 0x00, 0x02);                                      // 항목 2개
        writeBytes(tiff, 0x01, 0x12, 0x00, 0x03, 0, 0, 0, 1, 0, orientation, 0, 0); // Orientation
        int strOffset = 8 + 2 + 24 + 4;
        writeBytes(tiff, 0x01, 0x0E, 0x00, 0x02);                         // ImageDescription, ASCII
        writeBytes(tiff, 0, 0, 0, s.length);
        writeBytes(tiff, 0, 0, 0, strOffset);
        writeBytes(tiff, 0, 0, 0, 0);                                      // 다음 IFD 없음
        tiff.writeBytes(s);
        return segment(0xE1, concat("Exif\0\0".getBytes(StandardCharsets.ISO_8859_1), tiff.toByteArray()));
    }

    static byte[] segment(int marker, byte[] payload) {
        int len = payload.length + 2;
        return concat(new byte[]{(byte) 0xFF, (byte) marker, (byte) (len >>> 8), (byte) len}, payload);
    }

    /** 진짜 JPEG 의 SOI 바로 뒤에 세그먼트들을 끼워 넣는다 */
    static byte[] injectAfterSoi(byte[] jpeg, byte[]... segments) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, 2);
        for (byte[] s : segments) {
            out.writeBytes(s);
        }
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    static byte[] pngChunk(String type, byte[] data) {
        byte[] t = type.getBytes(StandardCharsets.ISO_8859_1);
        CRC32 crc = new CRC32();
        crc.update(t);
        crc.update(data);
        long c = crc.getValue();
        return concat(be32(data.length), t, data, be32((int) c));
    }

    /** PNG 의 IEND 바로 앞에 청크를 끼워 넣는다 */
    static byte[] injectBeforeIend(byte[] png, byte[]... chunks) {
        int iend = png.length - 12;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(png, 0, iend);
        for (byte[] c : chunks) {
            out.writeBytes(c);
        }
        out.write(png, iend, 12);
        return out.toByteArray();
    }

    static byte[] webpChunk(String fourcc, byte[] data) {
        byte[] head = concat(fourcc.getBytes(StandardCharsets.ISO_8859_1), le32(data.length));
        return (data.length % 2 == 1) ? concat(head, data, new byte[]{0}) : concat(head, data);
    }

    static byte[] riff(byte[]... chunks) {
        byte[] body = concat("WEBP".getBytes(StandardCharsets.ISO_8859_1), concat(chunks));
        return concat("RIFF".getBytes(StandardCharsets.ISO_8859_1), le32(body.length), body);
    }

    static boolean contains(byte[] hay, String needle) {
        return contains(hay, needle.getBytes(StandardCharsets.ISO_8859_1));
    }

    static boolean contains(byte[] hay, byte[] n) {
        outer:
        for (int i = 0; i + n.length <= hay.length; i++) {
            for (int k = 0; k < n.length; k++) {
                if (hay[i + k] != n[k]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    static int indexOf(byte[] hay, String needle) {
        byte[] n = needle.getBytes(StandardCharsets.ISO_8859_1);
        outer:
        for (int i = 0; i + n.length <= hay.length; i++) {
            for (int k = 0; k < n.length; k++) {
                if (hay[i + k] != n[k]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    static void assertSamePixels(byte[] a, byte[] b) throws IOException {
        BufferedImage x = ImageIO.read(new ByteArrayInputStream(a));
        BufferedImage y = ImageIO.read(new ByteArrayInputStream(b));
        assertThat(y).as("메타데이터를 걷은 뒤에도 디코딩돼야 한다").isNotNull();
        assertThat(y.getWidth()).isEqualTo(x.getWidth());
        assertThat(y.getHeight()).isEqualTo(x.getHeight());
        for (int yy = 0; yy < x.getHeight(); yy++) {
            for (int xx = 0; xx < x.getWidth(); xx++) {
                assertThat(y.getRGB(xx, yy)).isEqualTo(x.getRGB(xx, yy));
            }
        }
    }

    static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.writeBytes(p);
        }
        return out.toByteArray();
    }

    static void writeBytes(ByteArrayOutputStream out, int... b) {
        for (int v : b) {
            out.write(v);
        }
    }

    static byte[] be32(int v) {
        return new byte[]{(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
    }

    static byte[] le32(int v) {
        return new byte[]{(byte) v, (byte) (v >>> 8), (byte) (v >>> 16), (byte) (v >>> 24)};
    }

    // ── JPEG ─────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("JPEG")
    class Jpeg {

        @Test
        @DisplayName("EXIF(위치 대신 비밀 문자열)·XMP·IPTC·주석이 사라지고, 픽셀은 그대로다")
        void stripsMetadataKeepsPixels() throws IOException {
            byte[] clean = encode(sample(), "jpg");
            byte[] dirty = injectAfterSoi(clean,
                    exifApp1(1, LOCATION_MARK),
                    segment(0xE1, concat("http://ns.adobe.com/xap/1.0/\0".getBytes(StandardCharsets.ISO_8859_1),
                            "<x:xmpmeta>XMP-SECRET</x:xmpmeta>".getBytes(StandardCharsets.ISO_8859_1))),
                    segment(0xED, "Photoshop 3.0\0IPTC-SECRET".getBytes(StandardCharsets.ISO_8859_1)),
                    segment(0xFE, "COMMENT-SECRET".getBytes(StandardCharsets.ISO_8859_1)));
            assertThat(contains(dirty, LOCATION_MARK)).as("준비: 비밀이 실제로 들어 있다").isTrue();

            byte[] out = ImageMetadataStripper.strip(dirty, "jpg");

            assertThat(contains(out, LOCATION_MARK)).isFalse();
            assertThat(contains(out, "XMP-SECRET")).isFalse();
            assertThat(contains(out, "IPTC-SECRET")).isFalse();
            assertThat(contains(out, "COMMENT-SECRET")).isFalse();
            assertThat(contains(out, "Exif")).as("정방향(1)이면 EXIF 를 아예 안 남긴다").isFalse();
            assertThat(contains(out, "JFIF")).as("JFIF(APP0)는 남긴다").isTrue();
            assertSamePixels(dirty, out);
        }

        @Test
        @DisplayName("회전값(Orientation)만 남긴다 — 지우면 세로 사진이 눕는다")
        void keepsOrientationOnly() throws IOException {
            byte[] dirty = injectAfterSoi(encode(sample(), "jpg"), exifApp1(6, LOCATION_MARK));

            byte[] out = ImageMetadataStripper.strip(dirty, "jpg");

            assertThat(contains(out, LOCATION_MARK)).isFalse();
            int exif = indexOf(out, "Exif\0\0");
            assertThat(exif).as("회전값을 담은 최소 EXIF").isPositive();
            assertThat(ImageMetadataStripper.readOrientation(out, exif + 6, out.length)).isEqualTo(6);
            assertSamePixels(dirty, out);
        }

        @Test
        @DisplayName("리틀엔디안(II) EXIF 의 회전값도 읽는다")
        void readsLittleEndianOrientation() {
            byte[] tiff = {'I', 'I', 0x2A, 0x00, 8, 0, 0, 0,
                    1, 0,
                    0x12, 0x01, 3, 0, 1, 0, 0, 0, 8, 0, 0, 0,
                    0, 0, 0, 0};
            assertThat(ImageMetadataStripper.readOrientation(tiff, 0, tiff.length)).isEqualTo(8);
        }

        @Test
        @DisplayName("메타데이터가 없으면 바이트가 그대로다")
        void noMetadataUnchanged() throws IOException {
            byte[] clean = encode(sample(), "jpg");
            assertThat(ImageMetadataStripper.strip(clean, "jpg")).isEqualTo(clean);
        }

        @Test
        @DisplayName("EOI 뒤에 붙은 것(모션 포토 영상·보조 이미지)은 버린다 — 그 안에도 위치가 들어 있다")
        void dropsTrailerAfterEoi() throws IOException {
            byte[] clean = encode(sample(), "jpg");
            byte[] second = injectAfterSoi(clean, exifApp1(1, LOCATION_MARK));
            byte[] dirty = concat(clean, second, ("ftypmp42" + LOCATION_MARK).getBytes(StandardCharsets.ISO_8859_1));

            assertThat(ImageMetadataStripper.strip(dirty, "jpg")).isEqualTo(clean);
        }

        @Test
        @DisplayName("프로그레시브(SOS 여러 번)는 끝까지 남고, 스캔 사이에 낀 주석은 지운다")
        void progressiveKeepsAllScans() throws IOException {
            byte[] clean = encodeProgressive(noise());
            int secondSos = nthSos(clean, 2);
            assertThat(secondSos).as("준비: SOS 가 두 번 이상 나온다").isPositive();
            byte[] dirty = concat(java.util.Arrays.copyOf(clean, secondSos),
                    segment(0xFE, LOCATION_MARK.getBytes(StandardCharsets.ISO_8859_1)),
                    java.util.Arrays.copyOfRange(clean, secondSos, clean.length));

            byte[] out = ImageMetadataStripper.strip(dirty, "jpg");

            assertThat(out).isEqualTo(clean);
            assertSamePixels(clean, out);
        }

        @Test
        @DisplayName("색 프로필(ICC)·Adobe 는 남기고, 그 밖의 APPn 은 지운다")
        void keepsOnlyKnownAppSegments() throws IOException {
            byte[] icc = segment(0xE2, "ICC_PROFILE\0\1\1PROFILE".getBytes(StandardCharsets.ISO_8859_1));
            byte[] mpf = segment(0xE2, "MPF\0MPF-SECRET".getBytes(StandardCharsets.ISO_8859_1));
            byte[] vendor = segment(0xEB, "VENDOR-SECRET".getBytes(StandardCharsets.ISO_8859_1));
            byte[] adobe = segment(0xEE, new byte[]{'A', 'd', 'o', 'b', 'e', 0, 100, 0, 0, 0, 0, 1});

            byte[] out = ImageMetadataStripper.strip(
                    injectAfterSoi(encode(sample(), "jpg"), icc, mpf, vendor, adobe), "jpg");

            assertThat(contains(out, icc)).isTrue();
            assertThat(contains(out, adobe)).isTrue();
            assertThat(contains(out, "MPF-SECRET")).isFalse();
            assertThat(contains(out, "VENDOR-SECRET")).isFalse();
        }

        @Test
        @DisplayName("EXIF 의 IFD 위치가 터무니없이 커도 배열 밖을 읽지 않고 회전 없음으로 본다")
        void hugeIfdOffsetIsIgnored() {
            for (int ifd : new int[]{0xFFFFFFFF, Integer.MAX_VALUE, Integer.MAX_VALUE - 7}) {
                byte[] tiff = concat(new byte[]{'M', 'M', 0, 0x2A}, be32(ifd), new byte[16]);
                assertThat(ImageMetadataStripper.readOrientation(tiff, 0, tiff.length)).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("세그먼트가 잘렸으면 거절한다 — «못 지웠으니 원본 저장» 은 하지 않는다")
        void truncatedRejected() {
            byte[] truncated = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10, 'J', 'F', 'I', 'F', 0, 1};
            assertThatThrownBy(() -> ImageMetadataStripper.strip(truncated, "jpg"))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("SOS·EOI 가 없으면 거절한다")
        void noScanRejected() {
            byte[] onlyHeader = concat(new byte[]{(byte) 0xFF, (byte) 0xD8}, segment(0xE0, new byte[14]));
            assertThatThrownBy(() -> ImageMetadataStripper.strip(onlyHeader, "jpg"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    // ── PNG ──────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("PNG")
    class Png {

        @Test
        @DisplayName("tEXt·iTXt·zTXt·eXIf·tIME 를 지우고 픽셀은 그대로다")
        void stripsTextChunks() throws IOException {
            byte[] clean = encode(sample(), "png");
            byte[] dirty = injectBeforeIend(clean,
                    pngChunk("tEXt", ("Comment\0" + LOCATION_MARK).getBytes(StandardCharsets.ISO_8859_1)),
                    pngChunk("iTXt", "XML:com.adobe.xmp\0\0\0\0\0ITXT-SECRET".getBytes(StandardCharsets.ISO_8859_1)),
                    pngChunk("eXIf", "MM\0*EXIF-SECRET".getBytes(StandardCharsets.ISO_8859_1)),
                    pngChunk("tIME", new byte[]{0x07, (byte) 0xEA, 12, 4, 10, 0, 0}));
            assertThat(contains(dirty, LOCATION_MARK)).isTrue();

            byte[] out = ImageMetadataStripper.strip(dirty, "png");

            assertThat(contains(out, LOCATION_MARK)).isFalse();
            assertThat(contains(out, "ITXT-SECRET")).isFalse();
            assertThat(contains(out, "EXIF-SECRET")).isFalse();
            assertThat(contains(out, "tIME")).isFalse();
            assertThat(out).isEqualTo(clean);
            assertSamePixels(dirty, out);
        }

        @Test
        @DisplayName("IEND 가 없으면 거절한다")
        void noIendRejected() throws IOException {
            byte[] clean = encode(sample(), "png");
            byte[] cut = java.util.Arrays.copyOf(clean, clean.length - 12);
            assertThatThrownBy(() -> ImageMetadataStripper.strip(cut, "png"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    // ── WebP ─────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("WebP (구조만 — JDK 기본 ImageIO 는 WebP 를 못 읽는다)")
    class Webp {

        @Test
        @DisplayName("EXIF·XMP 청크를 지우고 VP8X 플래그를 내리고, ICC·이미지 청크와 RIFF 크기는 맞춘다")
        void stripsExifAndXmp() {
            byte[] vp8xData = {0x2C, 0, 0, 0, 7, 0, 0, 5, 0, 0};  // ICC(0x20)|EXIF(0x08)|XMP(0x04)
            byte[] iccp = webpChunk("ICCP", new byte[]{1, 2, 3});
            byte[] image = webpChunk("VP8L", new byte[]{0x2F, 9, 8, 7, 6});
            byte[] dirty = riff(
                    webpChunk("VP8X", vp8xData),
                    iccp,
                    image,
                    webpChunk("EXIF", LOCATION_MARK.getBytes(StandardCharsets.ISO_8859_1)),
                    webpChunk("XMP ", "XMP-SECRET".getBytes(StandardCharsets.ISO_8859_1)));

            byte[] out = ImageMetadataStripper.strip(dirty, "webp");

            assertThat(contains(out, LOCATION_MARK)).isFalse();
            assertThat(contains(out, "XMP-SECRET")).isFalse();
            assertThat(contains(out, "EXIF")).isFalse();
            assertThat(contains(out, iccp)).as("색 프로필은 남긴다").isTrue();
            assertThat(contains(out, image)).as("이미지 청크는 바이트 그대로").isTrue();
            int vp8x = indexOf(out, "VP8X");
            assertThat(out[vp8x + 8]).as("ICC 플래그만 남는다").isEqualTo((byte) 0x20);
            int riffSize = (out[4] & 0xFF) | (out[5] & 0xFF) << 8 | (out[6] & 0xFF) << 16 | (out[7] & 0xFF) << 24;
            assertThat(riffSize).isEqualTo(out.length - 8);
        }

        @Test
        @DisplayName("RIFF 크기가 파일보다 크면 거절한다")
        void riffSizeLiesRejected() {
            byte[] bad = riff(webpChunk("VP8L", new byte[]{1, 2}));
            bad[4] = (byte) 0x7F; // 크기를 부풀린다
            assertThatThrownBy(() -> ImageMetadataStripper.strip(bad, "webp"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
