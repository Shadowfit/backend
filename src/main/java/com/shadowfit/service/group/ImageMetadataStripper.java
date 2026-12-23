package com.shadowfit.service.group;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * 피드 사진에서 <b>메타데이터만</b> 걷어낸다 — 픽셀은 다시 인코딩하지 않는다(화질·비용 그대로).
 *
 * <p><b>왜 필요한가.</b> 피드 사진은 인증 없는 URL 로 내려간다({@code FeedPhotoController}). 휴대폰 사진에는 EXIF 로
 * <b>촬영 위치(GPS)</b>·기기·시각이 들어 있을 수 있는데, 서버가 그대로 저장하면 URL 을 받은 사람 누구나 꺼낼 수 있다.
 * 앱이 {@code quality: 0.7} 로 다시 인코딩하지만 플랫폼마다 EXIF 를 남기는지가 달라 거기에 기대지 않는다 — 서버가 강제한다.
 *
 * <p><b>남기는 것.</b> JPEG 의 회전값(EXIF Orientation) 하나 — 지우면 세로 사진이 눕는다. 회전값만 든 최소 EXIF 를 새로 쓴다.
 * 색 프로필(ICC, JPEG APP2·PNG iCCP·WebP ICCP)과 JFIF/Adobe 마커도 남긴다 — 색이 바뀌면 안 된다.
 *
 * <p><b>지우는 것.</b>
 * <ul>
 *   <li>JPEG: APP1(EXIF·XMP), APP13(IPTC/Photoshop) 등 위에서 남긴다고 한 것 말고 모든 APPn, COM(주석),
 *       그리고 EOI 뒤에 붙은 것(모션 포토 영상·보조 이미지 — 자체 EXIF·위치를 가질 수 있다)</li>
 *   <li>PNG: eXIf, tEXt, zTXt, iTXt, tIME</li>
 *   <li>WebP: EXIF, «XMP » 청크 + VP8X 의 해당 플래그</li>
 * </ul>
 *
 * <p>구조가 깨진 파일은 {@link IllegalArgumentException} — 호출부가 업로드를 거절한다. «못 지웠으니 원본을 저장» 은
 * 이 클래스가 막으려는 바로 그 결과라 택하지 않는다.
 */
public final class ImageMetadataStripper {

    private ImageMetadataStripper() {
    }

    /** @param ext {@code FeedPhotoStorage.sniff} 가 판정한 형식: jpg · png · webp */
    public static byte[] strip(byte[] data, String ext) {
        return switch (ext) {
            case "jpg" -> stripJpeg(data);
            case "png" -> stripPng(data);
            case "webp" -> stripWebp(data);
            default -> throw new IllegalArgumentException("지원하지 않는 형식: " + ext);
        };
    }

    // ── JPEG ─────────────────────────────────────────────────────────────

    static final int ORIENTATION_TAG = 0x0112;

    static byte[] stripJpeg(byte[] d) {
        if (d.length < 4 || u8(d, 0) != 0xFF || u8(d, 1) != 0xD8) {
            throw new IllegalArgumentException("JPEG SOI 없음");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(d.length);
        out.write(0xFF);
        out.write(0xD8);
        int i = 2;
        while (i < d.length) {
            if (u8(d, i) != 0xFF) {
                throw new IllegalArgumentException("JPEG 마커 위치가 어긋났다: " + i);
            }
            // 마커 앞의 채움 바이트(0xFF 연속)는 건너뛴다
            int m = i + 1;
            while (m < d.length && u8(d, m) == 0xFF) {
                m++;
            }
            if (m >= d.length) {
                throw new IllegalArgumentException("JPEG 가 마커 중간에서 끝났다");
            }
            int marker = u8(d, m);
            if (marker == 0xD9) { // EOI — 그 뒤에 붙은 것(모션 포토 영상·보조 이미지)은 자체 위치 정보를 가질 수 있어 버린다
                out.write(0xFF);
                out.write(0xD9);
                return out.toByteArray();
            }
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) { // 길이 없는 단독 마커
                out.write(0xFF);
                out.write(marker);
                i = m + 1;
                continue;
            }
            if (m + 2 >= d.length) {
                throw new IllegalArgumentException("JPEG 세그먼트 길이가 없다");
            }
            int segLen = u16be(d, m + 1);
            int segEnd = m + 1 + segLen;
            if (segLen < 2 || segEnd > d.length) {
                throw new IllegalArgumentException("JPEG 세그먼트 길이가 파일 밖으로 나간다");
            }
            int payload = m + 3;
            if (marker == 0xE1) { // APP1 — EXIF 또는 XMP. 회전값만 살린다
                if (startsWith(d, payload, segEnd, "Exif\0\0")) {
                    int orientation = readOrientation(d, payload + 6, segEnd);
                    if (orientation >= 2 && orientation <= 8) {
                        writeMinimalExif(out, orientation);
                    }
                }
                // XMP 등 나머지 APP1 은 버린다
            } else if (isDroppedSegment(d, marker, payload, segEnd)) {
                // 화면에 그리는 데 필요 없는 APPn·COM — 버린다
            } else {
                out.write(0xFF);
                out.write(marker);
                out.write(d, m + 1, segLen);
            }
            i = segEnd;
            if (marker == 0xDA) { // SOS — 압축 데이터를 다음 마커까지 그대로 옮긴다(프로그레시브는 SOS 가 여러 번 나온다)
                int scanEnd = endOfScan(d, i);
                out.write(d, i, scanEnd - i);
                if (scanEnd == d.length) { // EOI 없이 끝난 파일 — 뒤에 남은 것이 없으니 그대로 받는다
                    return out.toByteArray();
                }
                i = scanEnd;
            }
        }
        throw new IllegalArgumentException("JPEG 에 SOS·EOI 가 없다");
    }

    /** 압축 데이터가 끝나는 곳(다음 마커의 0xFF 위치). {@code FF 00} 은 데이터, {@code FF D0~D7} 은 재시작 표시라 지나간다. */
    private static int endOfScan(byte[] d, int from) {
        for (int i = from; i + 1 < d.length; i++) {
            if (u8(d, i) != 0xFF) {
                continue;
            }
            int next = u8(d, i + 1);
            if (next != 0x00 && next != 0xFF && !(next >= 0xD0 && next <= 0xD7)) {
                return i;
            }
        }
        return d.length;
    }

    /**
     * 버릴 세그먼트인가(APP1 은 호출부가 따로 다룬다). 앱 전용 영역(APPn)은 <b>남길 것만</b> 정한다 — 제조사마다 무엇을
     * 넣는지 다 알 수 없다. 남기는 것은 APP0(JFIF)·APP2 중 색 프로필(ICC)·APP14(Adobe 색 변환)뿐이다. APP2 의 MPF(보조 이미지
     * 위치표)는 EOI 뒤를 버리면 없는 곳을 가리키므로 함께 버린다.
     */
    private static boolean isDroppedSegment(byte[] d, int marker, int payload, int segEnd) {
        if (marker == 0xFE) { // COM(주석)
            return true;
        }
        if (marker < 0xE0 || marker > 0xEF || marker == 0xE0 || marker == 0xEE) {
            return false;
        }
        return !(marker == 0xE2 && startsWith(d, payload, segEnd, "ICC_PROFILE\0"));
    }

    /** TIFF(EXIF 본문)의 IFD0 에서 Orientation 을 읽는다. 없거나 읽을 수 없으면 1(정방향). */
    static int readOrientation(byte[] d, int tiff, int end) {
        if (tiff + 8 > end) {
            return 1;
        }
        boolean le;
        if (d[tiff] == 'I' && d[tiff + 1] == 'I') {
            le = true;
        } else if (d[tiff] == 'M' && d[tiff + 1] == 'M') {
            le = false;
        } else {
            return 1;
        }
        if (u16(d, tiff + 2, le) != 42) {
            return 1;
        }
        long ifd = u32(d, tiff + 4, le);
        if (ifd < 8 || ifd > end - tiff - 2) { // int 로 바꾸기 전에 거른다 — 큰 값은 더하면 넘친다
            return 1;
        }
        int ifdPos = tiff + (int) ifd;
        int count = u16(d, ifdPos, le);
        for (int k = 0; k < count; k++) {
            int e = ifdPos + 2 + k * 12;
            if (e + 12 > end) {
                return 1;
            }
            if (u16(d, e, le) == ORIENTATION_TAG && u16(d, e + 2, le) == 3) { // SHORT
                return u16(d, e + 8, le);
            }
        }
        return 1;
    }

    /** 회전값 하나만 든 EXIF APP1 (빅엔디안 TIFF, IFD0 항목 1개). */
    static void writeMinimalExif(ByteArrayOutputStream out, int orientation) {
        byte[] seg = {
                (byte) 0xFF, (byte) 0xE1, 0x00, 0x22,                 // APP1, 길이 34(길이 필드 2 + 본문 32)
                'E', 'x', 'i', 'f', 0x00, 0x00,                       // EXIF 머리
                'M', 'M', 0x00, 0x2A, 0x00, 0x00, 0x00, 0x08,         // TIFF 머리: 빅엔디안, IFD0 은 8
                0x00, 0x01,                                           // 항목 1개
                0x01, 0x12, 0x00, 0x03, 0x00, 0x00, 0x00, 0x01,       // Orientation, SHORT, 1개
                0x00, (byte) orientation, 0x00, 0x00,                 // 값(왼쪽 정렬)
                0x00, 0x00, 0x00, 0x00                                // 다음 IFD 없음
        };
        out.write(seg, 0, seg.length);
    }

    // ── PNG ──────────────────────────────────────────────────────────────

    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final Set<String> PNG_DROP = Set.of("eXIf", "tEXt", "zTXt", "iTXt", "tIME");

    static byte[] stripPng(byte[] d) {
        if (!startsWith(d, 0, d.length, PNG_SIGNATURE)) {
            throw new IllegalArgumentException("PNG 서명 없음");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(d.length);
        out.write(d, 0, 8);
        int i = 8;
        while (i < d.length) {
            if (i + 12 > d.length) {
                throw new IllegalArgumentException("PNG 청크가 잘렸다");
            }
            long len = u32(d, i, false);
            if (len > d.length) {
                throw new IllegalArgumentException("PNG 청크 길이가 파일 밖으로 나간다");
            }
            int total = 12 + (int) len;
            if (i + total > d.length) {
                throw new IllegalArgumentException("PNG 청크가 잘렸다");
            }
            String type = new String(d, i + 4, 4, StandardCharsets.ISO_8859_1);
            if (!PNG_DROP.contains(type)) {
                out.write(d, i, total);
            }
            i += total;
            if (type.equals("IEND")) {
                return out.toByteArray();
            }
        }
        throw new IllegalArgumentException("PNG 에 IEND 가 없다");
    }

    // ── WebP ─────────────────────────────────────────────────────────────

    private static final int VP8X_FLAG_EXIF = 0x08;
    private static final int VP8X_FLAG_XMP = 0x04;

    static byte[] stripWebp(byte[] d) {
        if (d.length < 12 || !startsWith(d, 0, 4, "RIFF") || !startsWith(d, 8, 12, "WEBP")) {
            throw new IllegalArgumentException("WebP 머리 없음");
        }
        long riffSize = u32(d, 4, true);
        int end = (int) Math.min(d.length, 8 + riffSize);
        if (8 + riffSize > d.length) {
            throw new IllegalArgumentException("WebP RIFF 크기가 파일보다 크다");
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream(d.length);
        body.write('W');
        body.write('E');
        body.write('B');
        body.write('P');
        int i = 12;
        while (i < end) {
            if (i + 8 > end) {
                throw new IllegalArgumentException("WebP 청크가 잘렸다");
            }
            String fourcc = new String(d, i, 4, StandardCharsets.ISO_8859_1);
            long size = u32(d, i + 4, true);
            long padded = size + (size & 1);
            if (i + 8 + padded > end) {
                throw new IllegalArgumentException("WebP 청크 길이가 파일 밖으로 나간다");
            }
            int total = 8 + (int) padded;
            if (fourcc.equals("EXIF") || fourcc.equals("XMP ")) {
                // 버린다
            } else if (fourcc.equals("VP8X") && size >= 1) {
                byte[] chunk = java.util.Arrays.copyOfRange(d, i, i + total);
                chunk[8] = (byte) (chunk[8] & ~(VP8X_FLAG_EXIF | VP8X_FLAG_XMP));
                body.write(chunk, 0, chunk.length);
            } else {
                body.write(d, i, total);
            }
            i += total;
        }
        byte[] b = body.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream(b.length + 8);
        out.write('R');
        out.write('I');
        out.write('F');
        out.write('F');
        int size = b.length; // «WEBP» + 청크들
        out.write(size & 0xFF);
        out.write((size >>> 8) & 0xFF);
        out.write((size >>> 16) & 0xFF);
        out.write((size >>> 24) & 0xFF);
        out.write(b, 0, b.length);
        return out.toByteArray();
    }

    // ── 바이트 도우미 ───────────────────────────────────────────────────────

    private static int u8(byte[] d, int i) {
        return d[i] & 0xFF;
    }

    private static int u16be(byte[] d, int i) {
        return (u8(d, i) << 8) | u8(d, i + 1);
    }

    private static int u16(byte[] d, int i, boolean le) {
        return le ? (u8(d, i) | (u8(d, i + 1) << 8)) : u16be(d, i);
    }

    private static long u32(byte[] d, int i, boolean le) {
        if (le) {
            return (long) u8(d, i) | ((long) u8(d, i + 1) << 8) | ((long) u8(d, i + 2) << 16) | ((long) u8(d, i + 3) << 24);
        }
        return ((long) u8(d, i) << 24) | ((long) u8(d, i + 1) << 16) | ((long) u8(d, i + 2) << 8) | (long) u8(d, i + 3);
    }

    private static boolean startsWith(byte[] d, int from, int end, String s) {
        return startsWith(d, from, end, s.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static boolean startsWith(byte[] d, int from, int end, byte[] p) {
        if (from + p.length > end || from + p.length > d.length) {
            return false;
        }
        for (int k = 0; k < p.length; k++) {
            if (d[from + k] != p[k]) {
                return false;
            }
        }
        return true;
    }
}
