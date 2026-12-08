package com.liuxy.webpan.album;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/** 文件名日期解析：EXIF/视频元数据缺失时的兜底来源 */
class MediaMetadataReaderTest {

    private final MediaMetadataReader reader = new MediaMetadataReader();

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
    }

    @Test
    void parsesWechatExportTimestamp() {
        LocalDateTime expected = LocalDateTime.ofInstant(
                Instant.ofEpochMilli(1704150245000L), ZoneId.systemDefault());
        assertThat(MediaMetadataReader.parseFileNameDate("mmexport1704150245000.jpg")).isEqualTo(expected);
    }

    @Test
    void rejectsNamesWithoutPlausibleDate() {
        assertThat(MediaMetadataReader.parseFileNameDate("photo.jpg")).isNull();
        assertThat(MediaMetadataReader.parseFileNameDate("IMG_1234.jpg")).isNull();
        assertThat(MediaMetadataReader.parseFileNameDate("2024-13-40_25-61-99.jpg")).isNull();
        assertThat(MediaMetadataReader.parseFileNameDate("1704150245000.jpg"))
                .as("没有 mmexport 前缀不解析纯时间戳").isNull();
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
}
