package com.liuxy.webpan.media;

import com.liuxy.webpan.config.WebpanProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** ffprobe 兜底：容器时间必须换算到本地时区，时长解析要挡住 N/A */
class FfprobeReaderTest {

    @Test
    void convertsUtcCreationTimeToLocalWallClock() {
        LocalDateTime expected = OffsetDateTime.parse("2023-01-21T03:03:54Z")
                .atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        assertThat(FfprobeReader.parseCreationTime("2023-01-21T03:03:54.000000Z")).isEqualTo(expected);
        assertThat(FfprobeReader.parseCreationTime("2023-01-21T03:03:54Z")).isEqualTo(expected);
    }

    @Test
    void keepsOffsetAndNaiveTimesAsWallClock() {
        // 带偏移的换算到本地；无偏移的原样当本地时间
        LocalDateTime expected = OffsetDateTime.parse("2023-01-21T11:03:54+08:00")
                .atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        assertThat(FfprobeReader.parseCreationTime("2023-01-21T11:03:54+08:00")).isEqualTo(expected);
        assertThat(FfprobeReader.parseCreationTime("2023-01-21 11:03:54"))
                .isEqualTo(LocalDateTime.of(2023, 1, 21, 11, 3, 54));
        assertThat(FfprobeReader.parseCreationTime("2023-01-21")).isEqualTo(LocalDateTime.of(2023, 1, 21, 0, 0));
        assertThat(FfprobeReader.parseCreationTime("not-a-time")).isNull();
        assertThat(FfprobeReader.parseCreationTime(null)).isNull();
        assertThat(FfprobeReader.parseCreationTime("  ")).isNull();
    }

    @Test
    void parsesDurationSeconds() {
        assertThat(FfprobeReader.parseDurationMs("16.730000")).isEqualTo(16730L);
        assertThat(FfprobeReader.parseDurationMs("0")).isNull();
        assertThat(FfprobeReader.parseDurationMs("-2")).isNull();
        assertThat(FfprobeReader.parseDurationMs("N/A")).isNull();
        assertThat(FfprobeReader.parseDurationMs("abc")).isNull();
        assertThat(FfprobeReader.parseDurationMs(null)).isNull();
    }

    @Test
    void probesRealFileAndReturnsNullForNonMedia(@TempDir Path dir) throws Exception {
        assumeTrue(ffmpegAvailable(), "无 ffmpeg/ffprobe，跳过实探用例");
        FfprobeReader reader = new FfprobeReader(props("ffmpeg"));
        assumeTrue(reader.available(), "ffprobe 不在 ffmpeg 同目录也不在 PATH 上");

        Path mp4 = dir.resolve("clip.mp4");
        Process process = new ProcessBuilder(List.of("ffmpeg", "-y", "-loglevel", "error",
                "-f", "lavfi", "-i", "color=c=black:s=32x24:r=10:d=1",
                "-c:v", "mpeg4", "-metadata", "creation_time=2023-01-21T03:03:54Z",
                "-f", "mp4", mp4.toString())).redirectErrorStream(true).start();
        assertThat(process.waitFor()).isEqualTo(0);

        FfprobeReader.Info info = reader.probe(mp4);
        assertThat(info).isNotNull();
        assertThat(info.creationTime()).isEqualTo(OffsetDateTime.parse("2023-01-21T03:03:54Z")
                .atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime());
        assertThat(info.durationMs()).isBetween(900L, 1300L);

        Path junk = dir.resolve("junk.mp4");
        Files.write(junk, new byte[]{1, 2, 3, 4});
        assertThat(reader.probe(junk)).isNull();
    }

    private static WebpanProperties props(String ffmpegPath) {
        return new WebpanProperties("", null, ffmpegPath, true, false, 600_000, true, 720,
                0, false, 30, 4, 0, false, 100, 4_194_304);
    }

    private static boolean ffmpegAvailable() {
        try {
            return new ProcessBuilder("ffmpeg", "-version").start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
