package com.liuxy.webpan.fs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class MediaTypes {

    public static final Set<String> IMAGE_EXTS = Set.of(
            "jpg", "jpeg", "png", "gif", "bmp", "webp", "heic", "heif", "avif", "tif", "tiff");

    public static final Set<String> VIDEO_EXTS = Set.of(
            "mp4", "m4v", "mov", "webm", "mkv", "avi", "3gp", "ts", "m2ts", "wmv", "flv");

    public static final Set<String> AUDIO_EXTS = Set.of(
            "mp3", "flac", "wav", "aac", "m4a", "ogg", "opus", "wma");

    private static final Map<String, String> MIME = Map.ofEntries(
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("png", "image/png"),
            Map.entry("gif", "image/gif"),
            Map.entry("bmp", "image/bmp"),
            Map.entry("webp", "image/webp"),
            Map.entry("heic", "image/heic"),
            Map.entry("heif", "image/heif"),
            Map.entry("avif", "image/avif"),
            Map.entry("tif", "image/tiff"),
            Map.entry("tiff", "image/tiff"),
            Map.entry("mp4", "video/mp4"),
            Map.entry("m4v", "video/x-m4v"),
            Map.entry("mov", "video/quicktime"),
            Map.entry("webm", "video/webm"),
            Map.entry("mkv", "video/x-matroska"),
            Map.entry("avi", "video/x-msvideo"),
            Map.entry("3gp", "video/3gpp"),
            Map.entry("ts", "video/mp2t"),
            Map.entry("m2ts", "video/mp2t"),
            Map.entry("wmv", "video/x-ms-wmv"),
            Map.entry("flv", "video/x-flv"),
            Map.entry("pdf", "application/pdf"),
            Map.entry("txt", "text/plain;charset=utf-8"),
            Map.entry("md", "text/markdown;charset=utf-8"),
            Map.entry("json", "application/json"),
            Map.entry("zip", "application/zip"),
            Map.entry("7z", "application/x-7z-compressed"),
            Map.entry("rar", "application/vnd.rar"),
            Map.entry("mp3", "audio/mpeg"),
            Map.entry("flac", "audio/flac"),
            Map.entry("wav", "audio/wav"),
            Map.entry("aac", "audio/aac"),
            Map.entry("m4a", "audio/mp4"),
            Map.entry("ogg", "audio/ogg"),
            Map.entry("opus", "audio/ogg"),
            Map.entry("wma", "audio/x-ms-wma"),
            Map.entry("ico", "image/vnd.microsoft.icon"),
            Map.entry("doc", "application/msword"),
            Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("xls", "application/vnd.ms-excel"),
            Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            Map.entry("ppt", "application/vnd.ms-powerpoint"),
            Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"));

    private MediaTypes() {
    }

    public static String extension(String name) {
        int i = name.lastIndexOf('.');
        return i < 0 || i == name.length() - 1 ? "" : name.substring(i + 1).toLowerCase(Locale.ROOT);
    }

    /** 返回 image / video / audio / null */
    public static String kind(String name) {
        String ext = extension(name);
        if (IMAGE_EXTS.contains(ext)) {
            return "image";
        }
        if (VIDEO_EXTS.contains(ext)) {
            return "video";
        }
        if (AUDIO_EXTS.contains(ext)) {
            return "audio";
        }
        return null;
    }

    public static String mime(String name) {
        return MIME.getOrDefault(extension(name), "application/octet-stream");
    }

    /**
     * 浏览器能直接解码的图片 MIME。
     * HEIC/HEIF/TIFF 不在其中（Chromium 与 Firefox 都不支持，只有 Safari 可以），
     * 这类图片得先转成 JPEG 才能“放大看原图”。
     */
    private static final Set<String> BROWSER_DECODABLE_IMAGES = Set.of(
            "image/jpeg", "image/png", "image/gif", "image/webp", "image/bmp", "image/avif",
            "image/svg+xml", "image/vnd.microsoft.icon");

    public static boolean browserDecodableImage(String mime) {
        return mime != null && BROWSER_DECODABLE_IMAGES.contains(mime.toLowerCase(Locale.ROOT));
    }

    /** 由 MIME 反推媒体类型；认不出返回 null */
    public static String kindOfMime(String mime) {
        if (mime == null) {
            return null;
        }
        String lower = mime.toLowerCase(Locale.ROOT);
        if (lower.startsWith("image/")) {
            return "image";
        }
        if (lower.startsWith("video/")) {
            return "video";
        }
        if (lower.startsWith("audio/")) {
            return "audio";
        }
        return null;
    }

    /** 只需读文件头这么多字节就能定格式 */
    public static final int SNIFF_BYTES = 32;

    /**
     * 按魔数定真实 MIME；读不到或认不出返回 null（调用方退回扩展名）。
     * 扩展名会骗人：本库就有 14 个 .png 实为 HEIC、16 个 .jpg 实为 PNG。
     */
    public static String sniffMime(Path file) {
        try (var in = Files.newInputStream(file)) {
            byte[] head = new byte[SNIFF_BYTES];
            int read = in.readNBytes(head, 0, head.length);
            String token = sniffFormat(head, read);
            return token == null ? null : MIME.get(token);
        } catch (IOException e) {
            return null;
        }
    }

    /** 返回 MIME 表里的键名（jpeg/png/heic/…），认不出返回 null */
    public static String sniffFormat(byte[] head, int length) {
        // 补零到固定长度，下面所有下标读取都不用再判边界（零字节不会碰巧匹配上任何魔数）
        byte[] h = new byte[SNIFF_BYTES];
        System.arraycopy(head, 0, h, 0, Math.min(Math.min(length, head.length), SNIFF_BYTES));
        int b0 = h[0] & 0xFF;
        int b1 = h[1] & 0xFF;
        int b2 = h[2] & 0xFF;
        int b3 = h[3] & 0xFF;
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) {
            return "jpeg";
        }
        if (b0 == 0x89 && b1 == 'P' && b2 == 'N' && b3 == 'G') {
            return "png";
        }
        if (b0 == 'G' && b1 == 'I' && b2 == 'F' && b3 == '8') {
            return "gif";
        }
        if (b0 == 'B' && b1 == 'M') {
            return "bmp";
        }
        if (h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F'
                && h[8] == 'W' && h[9] == 'E' && h[10] == 'B') {
            // RIFF....WEBP（图片）/ RIFF....WEBV（早期 WebM 视频）
            return h[11] == 'P' ? "webp" : h[11] == 'V' ? "webm" : null;
        }
        if (h[4] == 'f' && h[5] == 't' && h[6] == 'y' && h[7] == 'p') {
            String brand = new String(h, 8, 4, StandardCharsets.US_ASCII).toLowerCase(Locale.ROOT);
            return switch (brand) {
                case "mif1", "msf1", "heic", "heix", "hevc", "hevx", "heim", "hixi", "hsxq", "hevm", "hems"
                        -> "heic";
                case "avif", "avis" -> "avif";
                case "qt  " -> "mov";
                case "isom", "iso2", "iso4", "iso5", "iso6", "mp41", "mp42", "avc1", "f4v " -> "mp4";
                case "m4a " -> "m4a";
                default -> null;
            };
        }
        if ((b0 == 'I' && b1 == 'I' && b2 == 0x2A && b3 == 0x00) || (b0 == 'M' && b1 == 'M' && b2 == 0x00 && b3 == 0x2A)) {
            return "tiff";
        }
        if (b0 == 0x00 && b1 == 0x00 && b2 == 0x01 && b3 == 0x00) {
            return "ico";
        }
        if (b0 == 'P' && b1 == 'K' && b2 == 0x03 && b3 == 0x04) {
            return null;   // zip 一类，不当媒体看
        }
        return null;
    }
}
