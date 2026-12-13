package com.liuxy.webpan.fs;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MediaTypesTest {

    @Test
    void kindRecognizesImagesCaseInsensitively() {
        assertEquals("image", MediaTypes.kind("photo.JPG"));
        assertEquals("image", MediaTypes.kind("a.webp"));
        assertEquals("image", MediaTypes.kind("a.heic"));
    }

    @Test
    void kindRecognizesVideoAndAudio() {
        assertEquals("video", MediaTypes.kind("clip.mp4"));
        assertEquals("audio", MediaTypes.kind("song.flac"));
    }

    @Test
    void kindReturnsNullForOtherFiles() {
        assertNull(MediaTypes.kind("doc.pdf"));
        assertNull(MediaTypes.kind("archive.zip"));
        assertNull(MediaTypes.kind("noext"));
    }

    @Test
    void mimeFallsBackToOctetStream() {
        assertEquals("image/jpeg", MediaTypes.mime("a.jpg"));
        assertEquals("audio/mpeg", MediaTypes.mime("a.mp3"));
        assertEquals("application/octet-stream", MediaTypes.mime("a.unknown"));
    }

    @Test
    void sniffLooksAtMagicBytesNotExtension() {
        assertEquals("jpeg", MediaTypes.sniffFormat(hex("ffd8ffe000104a464946"), 32));
        assertEquals("png", MediaTypes.sniffFormat(hex("89504e470d0a1a0a"), 32));
        assertEquals("gif", MediaTypes.sniffFormat(hex("474946383961"), 32));
        assertEquals("bmp", MediaTypes.sniffFormat(hex("424d"), 32));
        assertEquals("tiff", MediaTypes.sniffFormat(hex("49492a00"), 32));
        // RIFF....WEBP / RIFF....WEBV
        assertEquals("webp", MediaTypes.sniffFormat(concat(hex("52494646"), hex("00000000"), hex("57454250")), 32));
        assertEquals("webm", MediaTypes.sniffFormat(concat(hex("52494646"), hex("00000000"), hex("57454256")), 32));
        assertNull(MediaTypes.sniffFormat(hex("504b0304"), 32));
        assertNull(MediaTypes.sniffFormat(hex("255044462d312e"), 32));
        assertNull(MediaTypes.sniffFormat(new byte[2], 2));
    }

    @Test
    void sniffRecognizesHeicAndAvifBrands() {
        // 实际文件头：00 00 00 1c 66 74 79 70 68 65 69 63
        assertEquals("heic", MediaTypes.sniffFormat(brand("heic"), 32));
        assertEquals("heic", MediaTypes.sniffFormat(brand("mif1"), 32));
        assertEquals("heic", MediaTypes.sniffFormat(brand("heim"), 32));
        assertEquals("avif", MediaTypes.sniffFormat(brand("avif"), 32));
        assertEquals("mov", MediaTypes.sniffFormat(brand("qt  "), 32));
        assertEquals("mp4", MediaTypes.sniffFormat(brand("isom"), 32));
        assertEquals("mp4", MediaTypes.sniffFormat(brand("mp42"), 32));
        assertNull(MediaTypes.sniffFormat(brand("junk"), 32));
    }

    @Test
    void heicIsNotBrowserDecodable() {
        assertEquals("image/heic", MediaTypes.mime("a.heic"));
        assertFalse(MediaTypes.browserDecodableImage("image/heic"));
        assertFalse(MediaTypes.browserDecodableImage("image/tiff"));
        assertTrue(MediaTypes.browserDecodableImage("image/webp"));
        assertTrue(MediaTypes.browserDecodableImage("image/jpeg"));
        assertFalse(MediaTypes.browserDecodableImage("video/mp4"));
        assertFalse(MediaTypes.browserDecodableImage(null));
    }

    @Test
    void kindOfMimeMirrorsKind() {
        assertEquals("image", MediaTypes.kindOfMime("image/heic"));
        assertEquals("video", MediaTypes.kindOfMime("video/mp4"));
        assertEquals("audio", MediaTypes.kindOfMime("audio/mpeg"));
        assertNull(MediaTypes.kindOfMime("application/pdf"));
        assertNull(MediaTypes.kindOfMime(null));
    }

    private static byte[] brand(String brand) {
        return concat(hex("0000001c"), hex("66747970"), brand.getBytes(StandardCharsets.US_ASCII), new byte[20]);
    }

    private static byte[] hex(String value) {
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] out = new byte[length];
        int at = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, at, part.length);
            at += part.length;
        }
        return out;
    }
}
