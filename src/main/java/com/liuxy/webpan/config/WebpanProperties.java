package com.liuxy.webpan.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;

@ConfigurationProperties(prefix = "webpan")
public record WebpanProperties(
        /* 默认 ~/.webpan，见紧凑构造器兜底 */
        @DefaultValue("") String dataDir,
        /* webpan.auth.* 嵌套组；嵌套 record 才能让点分键正确绑定 */
        Auth auth,
        @DefaultValue("ffmpeg") String ffmpegPath,
        /* 启动时自动扫描从未扫描过的挂载 */
        @DefaultValue("true") boolean albumAutoScan,
        /* 定时增量扫描开关（外部文件变更自动进相册） */
        @DefaultValue("true") boolean albumPeriodicScan,
        /* 定时扫描间隔（毫秒） */
        @DefaultValue("600000") long albumScanIntervalMs,
        /* 是否启用目录指纹短路（关闭则每轮逐目录比对，仍不会重写未变更条目） */
        @DefaultValue("true") boolean albumDirFingerprint,
        /* 距上次全量核对超过该分钟数时，本轮忽略目录指纹重新比对（用于兜底就地覆盖的同名文件） */
        @DefaultValue("720") int albumFullSweepMinutes,
        /* 每轮扫描后预生成缩略图的最大条目数（按拍摄时间取最新，其余按需在访问时生成） */
        @DefaultValue("2000") int albumPregenerateLimit,
        /* 扫描完成后预生成缩略图（使用单线程池，避免首屏白块） */
        @DefaultValue("true") boolean albumPregenerateThumbnails,
        /* 回收站保留天数 */
        @DefaultValue("30") int recycleRetentionDays,
        /* 缩略图生成并发许可数 */
        @DefaultValue("4") int thumbnailConcurrency,
        /* 缩略图缓存占用上限（MB），超出后逐批淘汰最旧的目录桶；0 表示不限制 */
        @DefaultValue("4096") int thumbnailCacheMaxMb,
        /* 监听挂载目录变更，外部拷入的照片不等定时扫描即可进相册 */
        @DefaultValue("true") boolean albumWatch,
        /* 每个挂载最多注册的目录数（WatchService 每个目录一个 key） */
        @DefaultValue("20000") int albumWatchMaxDirs,
        /* 分块上传块大小（字节），默认 4MB */
        @DefaultValue("4194304") long uploadChunkSize
) {

    /** 认证组：配置文件使用 webpan.auth.password / max-failures / lock-minutes */
    public record Auth(
            @DefaultValue("admin") String password,
            @DefaultValue("5") int maxFailures,
            @DefaultValue("5") int lockMinutes) {

        public Auth {
            if (password == null || password.isBlank()) {
                password = "admin";
            }
            if (maxFailures <= 0) {
                maxFailures = 5;
            }
            if (lockMinutes <= 0) {
                lockMinutes = 5;
            }
        }
    }

    public WebpanProperties {
        if (dataDir == null || dataDir.isBlank()) {
            dataDir = Path.of(System.getProperty("user.home"), ".webpan").toString();
        }
        if (auth == null) {
            auth = new Auth("admin", 5, 5);
        }
        if (ffmpegPath == null) {
            ffmpegPath = "";
        }
        if (albumScanIntervalMs < 60_000) {
            albumScanIntervalMs = 60_000;
        }
        if (albumFullSweepMinutes < 1) {
            albumFullSweepMinutes = 720;
        }
        if (albumPregenerateLimit < 0) {
            albumPregenerateLimit = 0;
        }
        if (recycleRetentionDays <= 0) {
            recycleRetentionDays = 30;
        }
        if (thumbnailConcurrency <= 0) {
            thumbnailConcurrency = 4;
        }
        if (thumbnailCacheMaxMb < 0) {
            thumbnailCacheMaxMb = 0;
        }
        if (albumWatchMaxDirs <= 0) {
            albumWatchMaxDirs = 20000;
        }
        if (uploadChunkSize < 1024 * 1024) {
            uploadChunkSize = 4 * 1024 * 1024;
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
