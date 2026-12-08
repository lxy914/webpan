package com.liuxy.webpan.media;

import com.liuxy.webpan.config.WebpanProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.attribute.FileTime;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 缩略图缓存治理：过期失败标记、残留临时文件、超出容量上限时按目录桶淘汰最旧的一批。
 */
class ThumbnailCacheSweeperTest {

    @TempDir
    Path data;

    @Test
    void removesExpiredMarkersAndTempFilesButKeepsFreshOnes() throws Exception {
        Path bucket = Files.createDirectories(cache().resolve("ab"));
        Path staleMarker = Files.writeString(bucket.resolve("gone.fail"), "boom");
        Path freshMarker = Files.writeString(bucket.resolve("recent.fail"), "boom");
        Path staleTemp = cache().resolve("thumb-1.jpg");
        Files.write(staleTemp, new byte[10]);
        Path freshTemp = cache().resolve("thumb-2.jpg");
        Files.write(freshTemp, new byte[10]);
        backdate(staleMarker, 40);
        backdate(staleTemp, 40);

        ThumbnailCacheSweeper.Result result = sweeper(0).sweep();

        assertThat(result.markers()).isEqualTo(1);
        assertThat(result.temp()).isEqualTo(1);
        assertThat(Files.exists(staleMarker)).isFalse();
        assertThat(Files.exists(freshMarker)).as("未过期的失败标记要保留").isTrue();
        assertThat(Files.exists(staleTemp)).isFalse();
        assertThat(Files.exists(freshTemp)).as("正在生成的临时文件要保留").isTrue();
    }

    @Test
    void evictsOldestBucketsUntilBelowCap() throws Exception {
        Path cache = cache();
        byte[] payload = new byte[200 * 1024];
        for (String bucket : new String[]{"aa", "bb"}) {
            Path dir = Files.createDirectories(cache.resolve(bucket));
            for (int i = 0; i < 3; i++) {
                Files.write(dir.resolve("t" + i + ".jpg"), payload);
            }
        }
        // 600KB + 600KB，上限 1MB：淘汰最旧的桶直到降到 900KB 以下
        try (Stream<Path> files = Files.list(cache.resolve("aa"))) {
            for (Path p : files.toList()) {
                backdate(p, 20);
            }
        }

        ThumbnailCacheSweeper.Result result = sweeper(1).sweep();

        assertThat(result.buckets()).isEqualTo(1);
        assertThat(result.files()).isEqualTo(3);
        assertThat(result.bytes()).isGreaterThan(0);
        assertThat(Files.exists(cache.resolve("aa"))).as("最旧的桶整体回收").isFalse();
        try (Stream<Path> kept = Files.list(cache.resolve("bb"))) {
            assertThat(kept.count()).isEqualTo(3);
        }
    }

    @Test
    void doesNothingWhenBelowCap() throws Exception {
        Path dir = Files.createDirectories(cache().resolve("cc"));
        Files.write(dir.resolve("t.jpg"), new byte[1024]);
        backdate(dir.resolve("t.jpg"), 90);

        ThumbnailCacheSweeper.Result result = sweeper(1024).sweep();

        assertThat(result.buckets()).isZero();
        assertThat(Files.exists(dir.resolve("t.jpg"))).isTrue();
    }

    private Path cache() throws IOException {
        return Files.createDirectories(data.resolve("thumbnails"));
    }

    private ThumbnailCacheSweeper sweeper(int maxMb) {
        return new ThumbnailCacheSweeper(new WebpanProperties(data.toString(),
                new WebpanProperties.Auth("admin", 5, 5), "ffmpeg",
                false, false, 600_000L, true, 720, 0, false, 30, 4, maxMb, false, 100,
                4_194_304L));
    }

    private void backdate(Path file, long days) throws IOException {
        Files.setLastModifiedTime(file, FileTime.fromMillis(
                System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days)));
    }
}
