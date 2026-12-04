package com.liuxy.webpan.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;

@ConfigurationProperties(prefix = "webpan")
public record WebpanProperties(
        /* 默认 ~/.webpan，见紧凑构造器兜底 */
        @DefaultValue("") String dataDir,
        @DefaultValue("admin") String authPassword,
        @DefaultValue("ffmpeg") String ffmpegPath,
        /* 启动时自动扫描从未扫描过的挂载 */
        @DefaultValue("true") boolean albumAutoScan,
        /* 定时增量扫描开关（外部文件变更自动进相册） */
        @DefaultValue("true") boolean albumPeriodicScan,
        /* 定时扫描间隔（毫秒） */
        @DefaultValue("600000") long albumScanIntervalMs,
        /* 扫描完成后预生成缩略图（使用单线程池，避免首屏白块） */
        @DefaultValue("true") boolean albumPregenerateThumbnails,
        /* 回收站保留天数 */
        @DefaultValue("30") int recycleRetentionDays,
        /* 缩略图生成并发许可数 */
        @DefaultValue("4") int thumbnailConcurrency,
        /* 分块上传块大小（字节），默认 4MB */
        @DefaultValue("4194304") long uploadChunkSize,
        /* 登录失败多少次后锁定 */
        @DefaultValue("5") int authMaxFailures,
        /* 锁定时长（分钟） */
        @DefaultValue("5") int authLockMinutes
) {

    public WebpanProperties {
        if (dataDir == null || dataDir.isBlank()) {
            dataDir = Path.of(System.getProperty("user.home"), ".webpan").toString();
        }
        if (authPassword == null || authPassword.isBlank()) {
            authPassword = "admin";
        }
        if (ffmpegPath == null) {
            ffmpegPath = "";
        }
        if (albumScanIntervalMs < 60_000) {
            albumScanIntervalMs = 60_000;
        }
        if (recycleRetentionDays <= 0) {
            recycleRetentionDays = 30;
        }
        if (thumbnailConcurrency <= 0) {
            thumbnailConcurrency = 4;
        }
        if (uploadChunkSize < 1024 * 1024) {
            uploadChunkSize = 4 * 1024 * 1024;
        }
        if (authMaxFailures <= 0) {
            authMaxFailures = 5;
        }
        if (authLockMinutes <= 0) {
            authLockMinutes = 5;
        }
    }

    public Path dataPath() {
        return Path.of(dataDir).toAbsolutePath().normalize();
    }

    public Path recyclePath() {
        return dataPath().resolve("recycle");
    }

    public Path uploadsPath() {
        return dataPath().resolve("uploads");
    }

    public Path thumbnailsPath() {
        return dataPath().resolve("thumbnails");
    }
}
