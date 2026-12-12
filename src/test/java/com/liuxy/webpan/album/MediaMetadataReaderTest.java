package com.liuxy.webpan.album;

import com.liuxy.webpan.media.FfprobeReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 拍摄时间取值：EXIF 目录顺序、哨兵值过滤、文件名推断（含时间戳白名单）与容器时间。
 */
class MediaMetadataReaderTest {

    /** 单测不启外部进程：ffprobe 一律视为不可用 */
    private static final FfprobeReader NO_FFPROBE = new FfprobeReader(null) {
        @Override
        public Info probe(Path file) {
            return null;
        }
    };

    private final MediaMetadataReader reader = new MediaMetadataReader(NO_FFPROBE);

    /* ------------------------------------------------------------ EXIF 时间解析 */

    @Test
    void parsesExifDateTolerantly() {
        assertThat(MediaMetadataReader.parseExifDate("2023:01:28 15:53:43"))
                .isEqualTo(LocalDateTime.of(2023, 1, 28, 15, 53, 43));
        assertThat(MediaMetadataReader.parseExifDate("2023:01:28 15:53"))
                .as("缺秒（部分手机只写分）").isEqualTo(LocalDateTime.of(2023, 1, 28, 15, 53));
        assertThat(MediaMetadataReader.parseExifDate("2023:01:28"))
                .as("只有日期").isEqualTo(LocalDateTime.of(2023, 1, 28, 0, 0));
        assertThat(MediaMetadataReader.parseExifDate("2023-1-8 5:3:2"))
                .as("非零填充").isEqualTo(LocalDateTime.of(2023, 1, 8, 5, 3, 2));
        assertThat(MediaMetadataReader.parseExifDate("2023-01-28T15:53:43+08:00"))
                .as("ISO 带偏移时按墙上时间原样取").isEqualTo(LocalDateTime.of(2023, 1, 28, 15, 53, 43));
        assertThat(MediaMetadataReader.parseExifDate("0000:00:00 00:00:00")).isNull();
        assertThat(MediaMetadataReader.parseExifDate("2023:02:30 10:00:00")).isNull();
        assertThat(MediaMetadataReader.parseExifDate("   ")).isNull();
        assertThat(MediaMetadataReader.parseExifDate(null)).isNull();
    }

    @Test
    void credibleRejectsSentinelAndFutureTimes() {
        assertThat(MediaMetadataReader.credible(LocalDateTime.of(1970, 1, 1, 0, 0, 0)))
                .as("epoch 哨兵值").isNull();
        assertThat(MediaMetadataReader.credible(LocalDateTime.of(1904, 1, 1, 0, 0, 0)))
                .as("QuickTime 纪元零点").isNull();
        assertThat(MediaMetadataReader.credible(LocalDateTime.of(1904, 1, 1, 8, 0, 0)))
                .as("纪元零点换算成本地时区后带小时偏差，照样拦住").isNull();
        assertThat(MediaMetadataReader.credible(LocalDateTime.now().plusDays(30)))
                .as("相机时钟超前的行不通").isNull();
        assertThat(MediaMetadataReader.credible(LocalDateTime.of(1975, 6, 1, 0, 0, 0)))
                .as("真正的新年前老照片不误杀").isNotNull();
        assertThat(MediaMetadataReader.credible(LocalDateTime.now().minusDays(1))).isNotNull();
    }

    /* ------------------------------------------------------------ EXIF 目录顺序 */

    @Test
    void prefersSubIfdOriginalOverIfd0DateTime(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("both.jpg");
        Files.write(file, jpegWithExif("2001:01:01 00:00:00", "2019:05:06 07:08:09", 6));

        MediaMetadataReader.Meta meta = reader.read(file, "image", LocalDateTime.of(2030, 1, 1, 0, 0));

        assertThat(meta.source()).isEqualTo("exif");
        assertThat(meta.takenAt()).isEqualTo(LocalDateTime.of(2019, 5, 6, 7, 8, 9));
        assertThat(meta.orientation()).isEqualTo(6);
    }

    @Test
    void fallsBackToIfd0DateTimeWhenSubIfdMissing(@TempDir Path dir) throws IOException {
        // 实测该库 738 张退回 mtime 的老照片就是这个形态：只有 IFD0 的 Date/Time
        Path file = dir.resolve("ifd0only.jpg");
        Files.write(file, jpegWithExif("2011:01:02 08:13:27", null, 1));

        MediaMetadataReader.Meta meta = reader.read(file, "image", LocalDateTime.of(2030, 1, 1, 0, 0));

        assertThat(meta.source()).isEqualTo("exif0");
        assertThat(meta.takenAt()).isEqualTo(LocalDateTime.of(2011, 1, 2, 8, 13, 27));
        assertThat(meta.orientation()).isEqualTo(1);
    }

    @Test
    void ignoresSentinelExifTime(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("nodate.jpg");
        Files.write(file, jpegWithExif("1970:01:01 00:00:00", "1970:01:01 00:00:00", null));

        MediaMetadataReader.Meta meta = reader.read(file, "image", LocalDateTime.of(2020, 3, 4, 5, 6, 7));

        assertThat(meta.source()).isEqualTo("mtime");
        assertThat(meta.takenAt()).isEqualTo(LocalDateTime.of(2020, 3, 4, 5, 6, 7));
    }

    /* ------------------------------------------------------------ 视频容器时间 */

    @Test
    void readsMp4CreationTimeAsLocalAndPicksSizeFromTrack(@TempDir Path dir) throws Exception {
        assumeTrue(ffmpegAvailable(), "无 ffmpeg，跳过容器元数据用例");
        Path mp4 = dir.resolve("clip.mp4");
        // 容器里的 creation_time 是 UTC 03:03:54，本地（+08）应为 11:03:54
        generate(mp4, "2023-01-21T03:03:54", "mp4");

        MediaMetadataReader.Meta meta = reader.read(mp4, "video", LocalDateTime.of(2030, 1, 1, 0, 0));

        LocalDateTime expected = OffsetDateTime.parse("2023-01-21T03:03:54Z")
                .atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        assertThat(meta.source()).isEqualTo("video");
        assertThat(meta.takenAt()).isEqualTo(expected);
        assertThat(meta.durationMs()).isBetween(900L, 1300L);
        assertThat(meta.width()).isEqualTo(32);
        assertThat(meta.height()).isEqualTo(24);
    }

    /**
     * ffmpeg 没拿到 creation_time 时，mvhd 里写的是 0 → 1904-01-01（本地时区会带小时偏差）。
     * 这类哨兵值不能当拍摄时间，否则整个视频都堆到时间线最底部。
     */
    @Test
    void ignoresMp4EpochSentinel(@TempDir Path dir) throws Exception {
        assumeTrue(ffmpegAvailable(), "无 ffmpeg，跳过容器元数据用例");
        Path mp4 = dir.resolve("clip.mp4");
        Process process = new ProcessBuilder(List.of("ffmpeg", "-y", "-loglevel", "error",
                "-f", "lavfi", "-i", "color=c=black:s=32x24:r=10:d=1",
                "-c:v", "mpeg4", "-an", "-f", "mp4", mp4.toString())).redirectErrorStream(true).start();
        assertThat(process.waitFor()).isEqualTo(0);

        MediaMetadataReader.Meta meta = reader.read(mp4, "video", LocalDateTime.of(2022, 6, 6, 6, 6, 6));

        assertThat(meta.source()).isEqualTo("mtime");
        assertThat(meta.takenAt()).isEqualTo(LocalDateTime.of(2022, 6, 6, 6, 6, 6));
        assertThat(meta.durationMs()).isGreaterThan(0);   // 哨兵日期不影响时长
    }

    /* ------------------------------------------------------------ 文件名推断 */

    @Test
    void parsesCommonCameraAndScreenshotNames() {
        assertThat(MediaMetadataReader.parseFileNameDate("IMG_20240102_030405.jpg"))
                .isEqualTo(LocalDateTime.of(2024, 1, 2, 3, 4, 5));
        assertThat(MediaMetadataReader.parseFileNameDate("20240102_030405.mp4"))
                .isEqualTo(LocalDateTime.of(2024, 1, 2, 3, 4, 5));
        assertThat(MediaMetadataReader.parseFileNameDate("20240102030405.jpg"))
                .isEqualTo(LocalDateTime.of(2024, 1, 2, 3, 4, 5));
        assertThat(MediaMetadataReader.parseFileNameDate("Screenshot_2024-01-02-03-04-05.png"))
                .isEqualTo(LocalDateTime.of(2024, 1, 2, 3, 4, 5));
        assertThat(MediaMetadataReader.parseFileNameDate("QQ_2026-12-08_09-03-33.png"))
                .isEqualTo(LocalDateTime.of(2026, 12, 8, 9, 3, 33));
        assertThat(MediaMetadataReader.parseFileNameDate("2024-01-02 03:04:05.jpg"))
                .isEqualTo(LocalDateTime.of(2024, 1, 2, 3, 4, 5));
    }

    @Test
    void parsesDateOnlyNames() {
        assertThat(MediaMetadataReader.parseFileNameDate("2024-01-02.jpg"))
                .isEqualTo(LocalDateTime.of(2024, 1, 2, 0, 0));
        assertThat(MediaMetadataReader.parseFileNameDate("IMG_20240102.jpg"))
                .isEqualTo(LocalDateTime.of(2024, 1, 2, 0, 0));
        assertThat(MediaMetadataReader.parseFileNameDate("IMG-20240301-WA0001.jpg"))
                .as("WhatsApp 导出：日期段后面紧跟 -WA").isEqualTo(LocalDateTime.of(2024, 3, 1, 0, 0));
    }

    @Test
    void parsesCompactLongDigitRuns() {
        assertThat(MediaMetadataReader.parseFileNameDate("20230308113034308.jpg"))
                .as("17 位：日期+时间+序列号").isEqualTo(LocalDateTime.of(2023, 3, 8, 11, 30, 34));
        assertThat(MediaMetadataReader.parseFileNameDate("20230121110354_VID_20230121_110336.mp4"))
                .isEqualTo(LocalDateTime.of(2023, 1, 21, 11, 3, 54));
    }

    @Test
    void parsesWechatExportTimestamp() {
        LocalDateTime expected = LocalDateTime.ofInstant(
                Instant.ofEpochMilli(1704150245000L), ZoneId.systemDefault());
        assertThat(MediaMetadataReader.parseFileNameDate("mmexport1704150245000.jpg")).isEqualTo(expected);
        assertThat(MediaMetadataReader.parseFileNameDate("wx_camera_1695783113764.mp4"))
                .isEqualTo(LocalDateTime.ofInstant(Instant.ofEpochMilli(1695783113764L), ZoneId.systemDefault()));
    }

    @Test
    void rejectsNamesWithoutPlausibleDate() {
        assertThat(MediaMetadataReader.parseFileNameDate("photo.jpg")).isNull();
        assertThat(MediaMetadataReader.parseFileNameDate("IMG_1234.jpg")).isNull();
        assertThat(MediaMetadataReader.parseFileNameDate("2024-13-40_25-61-99.jpg")).isNull();
        assertThat(MediaMetadataReader.parseFileNameDate("1704150245000.jpg"))
                .as("主名整串是纯数字，更像 id 而不是时间戳").isNull();
        assertThat(MediaMetadataReader.parseFileNameDate("1022079141.jpeg"))
                .as("裸 10 位数字不当秒级时间戳").isNull();
        assertThat(MediaMetadataReader.parseFileNameDate("ab1695783113764.jpg"))
                .as("未知字母前缀不认时间戳").isNull();
        assertThat(MediaMetadataReader.parseFileNameDate("a1b2c3d4e5f6g7h8i9j0.jpg")).isNull();
        assertThat(MediaMetadataReader.parseFileNameDate("IMG_20991231_235959.jpg"))
                .as("未来日期不采信").isNull();
    }

    @Test
    void readFallsBackToFileNameBeforeMtime(@TempDir Path dir) throws IOException {
        // 无效 JPEG（无法读出 EXIF），验证文件名优先于 mtime
        Path file = dir.resolve("IMG_20240102_030405.jpg");
        Files.write(file, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9});

        MediaMetadataReader.Meta meta = reader.read(file, "image", LocalDateTime.of(2030, 5, 6, 7, 8, 9));

        assertThat(meta.takenAt()).isEqualTo(LocalDateTime.of(2024, 1, 2, 3, 4, 5));
        assertThat(meta.source()).isEqualTo("filename");
    }

    /* ------------------------------------------------------------ 辅助 */

    /**
     * 构造带 EXIF 的最小 JPEG。要点：DateTimeOriginal(36867) 在 Exif 子目录里，
     * 必须通过 IFD0 的 ExifIFDPointer(0x8769) 才能取到；Orientation(274) 规范位置是 IFD0。
     */
    private static byte[] jpegWithExif(String ifd0DateTime, String subDateTime, Integer orientation)
            throws IOException {
        List<int[]> ifd0Entries = new ArrayList<>();
        List<byte[]> ifd0Values = new ArrayList<>();
        if (orientation != null) {
            ifd0Entries.add(new int[]{0x0112, 3, 1, orientation});   // SHORT，值内联
        }
        if (ifd0DateTime != null) {
            ifd0Entries.add(new int[]{0x0132, 2, 20, -1});           // ASCII，偏移稍后算
            ifd0Values.add(ascii20(ifd0DateTime));
        }
        boolean sub = subDateTime != null;
        if (sub) {
            ifd0Entries.add(new int[]{0x8769, 4, 1, -1});            // ExifIFDPointer
        }

        int ifd0Len = 2 + 12 * ifd0Entries.size() + 4;
        int subIfdOffset = 8 + ifd0Len;
        int subLen = sub ? 2 + 12 + 4 : 0;
        int stringsOffset = 8 + ifd0Len + subLen;
        int nextString = stringsOffset;
        for (int[] entry : ifd0Entries) {
            if (entry[0] == 0x0132) {
                entry[3] = nextString;
                nextString += 20;
            } else if (entry[0] == 0x8769) {
                entry[3] = subIfdOffset;
            }
        }
        int subStringOffset = nextString;

        ByteArrayOutputStream tiff = new ByteArrayOutputStream();
        write16(tiff, 0x4949);          // II：小端
        write16(tiff, 42);
        write32(tiff, 8);               // IFD0 紧接头部
        write16(tiff, ifd0Entries.size());
        for (int[] e : ifd0Entries) {
            write16(tiff, e[0]);
            write16(tiff, e[1]);
            write32(tiff, e[2]);
            write32(tiff, e[3]);
        }
        write32(tiff, 0);               // 无 IFD1
        if (sub) {
            write16(tiff, 1);
            write16(tiff, 0x9003);      // DateTimeOriginal
            write16(tiff, 2);
            write32(tiff, 20);
            write32(tiff, subStringOffset);
            write32(tiff, 0);
        }
        for (byte[] value : ifd0Values) {
            tiff.write(value);
        }
        if (sub) {
            tiff.write(ascii20(subDateTime));
        }
        byte[] tiffBytes = tiff.toByteArray();

        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        jpeg.write(new byte[]{(byte) 0xFF, (byte) 0xD8});
        jpeg.write(new byte[]{(byte) 0xFF, (byte) 0xE1});
        int segmentLength = 2 + 6 + tiffBytes.length;
        write16Big(jpeg, segmentLength);
        jpeg.write(new byte[]{'E', 'x', 'i', 'f', 0, 0});
        jpeg.write(tiffBytes);
        jpeg.write(new byte[]{(byte) 0xFF, (byte) 0xD9});
        return jpeg.toByteArray();
    }

    private static byte[] ascii20(String text) {
        byte[] out = new byte[20];
        byte[] src = text.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(src, 0, out, 0, Math.min(19, src.length));
        out[Math.min(19, src.length)] = 0;
        return out;
    }

    private static void write16(OutputStream out, int value) throws IOException {
        out.write(value & 0xFF);
        out.write((value >> 8) & 0xFF);
    }

    private static void write16Big(OutputStream out, int value) throws IOException {
        out.write((value >> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void write32(OutputStream out, int value) throws IOException {
        write16(out, value & 0xFFFF);
        write16(out, (value >> 16) & 0xFFFF);
    }

    private static boolean ffmpegAvailable() {
        try {
            return new ProcessBuilder("ffmpeg", "-version").start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static void generate(Path target, String creationTimeUtc, String format) throws Exception {
        List<String> command = List.of("ffmpeg", "-y", "-loglevel", "error",
                "-f", "lavfi", "-i", "color=c=black:s=32x24:r=10:d=1",
                "-c:v", "mpeg4", "-metadata", "creation_time=" + creationTimeUtc + "Z",
                "-f", format, target.toString());
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        assertThat(process.waitFor()).as("ffmpeg 生成测试样本").isEqualTo(0);
        assertThat(Files.isRegularFile(target)).isTrue();
    }
}
