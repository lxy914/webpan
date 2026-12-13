package com.liuxy.webpan.media;

import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.config.WebpanProperties;
import com.liuxy.webpan.fs.MediaTypes;
import com.liuxy.webpan.storage.VirtualPathResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 缩略图服务：图片与视频统一由 ffmpeg 解码缩放（视频抽帧，图片直接解码），输出 JPEG。
 * ffmpeg 默认应用 EXIF/旋转元数据（autorotate），无需自行转正；HEIC/AVIF/WebP 等
 * ImageIO 不支持的格式也一并覆盖，JVM 与 native image 行为一致。
 * 生成结果按 路径+大小+修改时间+宽度档位 哈希缓存在数据目录。
 */
@Service
public class ThumbnailService {

    private static final Logger log = LoggerFactory.getLogger(ThumbnailService.class);

    /**
     * 宽度档位：请求归一到不小于自身的最小档位。
     * 否则 w=399/401/512 这类任意值会为同一张图各存一份副本并各解一次码。
     */
    private static final int[] WIDTH_BUCKETS = {128, 240, 400, 800, 1200, 1600};
    /** 缺省宽度（与 AlbumView 一致） */
    private static final int DEFAULT_WIDTH = 400;
    /** 特殊档位：不缩尺寸，只转格式（看原图用，上限 {@link #FULL_MAX_WIDTH}） */
    public static final int FULL_SIZE = 0;
    /** 全尺寸转码的宽度上限，免得 1 亿像素的图转出几十 MB */
    private static final int FULL_MAX_WIDTH = 4096;
    /**
     * 失败负缓存有效期。坏文件/不支持的格式若不记失败，每次请求都会重新尝试，
     * 单次最长可达 40s（两次超时）；到期后重试一次，
     * 给挂载恢复、安装 ffmpeg 等情况留出机会。
     */
    private static final long FAILURE_TTL_MS = TimeUnit.HOURS.toMillis(6);

    private final VirtualPathResolver resolver;
    private final WebpanProperties props;
    private final Path cacheDir;
    /** 限制并发生成数量，避免大量照片首屏同时抽帧/解码打满 CPU */
    private final Semaphore generatePermits;
    private volatile Boolean ffmpegAvailable;

    public ThumbnailService(VirtualPathResolver resolver, WebpanProperties props) throws IOException {
        this.resolver = resolver;
        this.props = props;
        this.cacheDir = props.thumbnailsPath();
        this.generatePermits = new Semaphore(Math.max(1, props.thumbnailConcurrency()));
        Files.createDirectories(cacheDir);
    }

    /**
     * 返回缓存后的缩略图文件路径。
     * width 传 {@link #FULL_SIZE}（0）表示不缩尺寸、只转成 JPEG，用于浏览器解不了的格式看原图。
     */
    public Path thumbnail(String virtualPath, int width) {
        VirtualPathResolver.Resolved resolved = resolver.resolve(virtualPath);
        Path file = resolved.physical();
        if (!Files.isRegularFile(file)) {
            throw ApiException.notFound("文件不存在");
        }
        String kind = MediaTypes.kind(file.getFileName().toString());
        if (kind == null) {
            throw ApiException.badRequest("不是图片或视频");
        }
        int w = bucket(width);

        // 版本键：文件被替换后大小/时间变化，正负缓存一起失效
        String version;
        try {
            version = virtualPath + "|" + Files.size(file) + "|" + Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            throw ApiException.notFound("文件不可访问");
        }
        Path cached = cachePath(hashOf(version + "|" + w), ".jpg");
        if (Files.isRegularFile(cached)) {
            return cached;
        }
        Path marker = cachePath(hashOf(version), ".fail");
        if (recentlyFailed(marker)) {
            throw ApiException.notFound("无法生成缩略图");
        }

        Path tmp;
        try {
            Files.createDirectories(cacheDir);
            tmp = Files.createTempFile(cacheDir, "thumb-", ".jpg");
        } catch (IOException e) {
            throw ApiException.notFound("无法创建缩略图缓存");
        }
        generatePermits.acquireUninterruptibly();
        try {
            // 排队期间可能已被其它请求生成，再查一次避免重复解码
            if (Files.isRegularFile(cached)) {
                return cached;
            }
            Result result = generate(file, kind, tmp, w);
            if (result == Result.DONE) {
                try {
                    Files.createDirectories(cached.getParent());
                    Files.move(tmp, cached, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException e) {
                    try {
                        Files.move(tmp, cached, StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException ex) {
                        throw ApiException.notFound("写入缩略图缓存失败");
                    }
                }
                deleteQuietly(marker);
                return cached;
            }
            // 解码器齐备仍失败才记失败；缺 ffmpeg 一类的“能力不足”不惩罚到 TTL
            if (result == Result.FAILED) {
                markFailure(marker);
            }
            throw ApiException.notFound("无法生成缩略图");
        } finally {
            generatePermits.release();
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // 临时文件清理失败不影响主流程
            }
        }
    }

    private enum Result { DONE, FAILED, UNAVAILABLE }

    /** 归一到固定宽度档位，兼做上下限限制；0 是“全尺寸转码”的约定值，不参与归档 */
    private static int bucket(int width) {
        if (width == FULL_SIZE) {
            return FULL_SIZE;
        }
        int w = width <= 0 ? DEFAULT_WIDTH : width;
        for (int bucket : WIDTH_BUCKETS) {
            if (w <= bucket) {
                return bucket;
            }
        }
        return WIDTH_BUCKETS[WIDTH_BUCKETS.length - 1];
    }

    private Path cachePath(String hash, String suffix) {
        return cacheDir.resolve(hash.substring(0, 2)).resolve(hash + suffix);
    }

    private boolean recentlyFailed(Path marker) {
        try {
            if (!Files.isRegularFile(marker)) {
                return false;
            }
            if (System.currentTimeMillis() - Files.getLastModifiedTime(marker).toMillis() < FAILURE_TTL_MS) {
                return true;
            }
            // 过期：删掉标记，本轮重新尝试
            Files.deleteIfExists(marker);
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    private void markFailure(Path marker) {
        try {
            Files.createDirectories(marker.getParent());
            Files.writeString(marker, LocalDateTime.now().toString());
        } catch (IOException e) {
            log.debug("写入缩略图失败标记失败: {}", e.getMessage());
        }
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 标记残留会在 TTL 后自行过期
        }
    }

    private Result generate(Path file, String kind, Path out, int width) {
        if (!ffmpegAvailable()) {
            return Result.UNAVAILABLE;   // 不记失败标记，装好 ffmpeg 后立即可用
        }
        // 视频尝试在 1 秒处抽帧，失败则取第一帧；图片直接解码（无需 seek）
        return generateWithFfmpeg(file, out, width, "video".equals(kind)) ? Result.DONE : Result.FAILED;
    }

    private boolean generateWithFfmpeg(Path file, Path out, int width, boolean isVideo) {
        return isVideo
                ? (runFfmpeg(file, out, width, true) || runFfmpeg(file, out, width, false))
                : runFfmpeg(file, out, width, false);
    }

    private boolean runFfmpeg(Path file, Path out, int width, boolean seek) {
        List<String> cmd = new ArrayList<>();
        cmd.add(props.ffmpegPath());
        cmd.add("-y");
        cmd.add("-loglevel");
        cmd.add("error");
        if (seek) {
            cmd.add("-ss");
            cmd.add("1");
        }
        cmd.add("-i");
        cmd.add(file.toString());
        cmd.add("-frames:v");
        cmd.add("1");
        int target = width == FULL_SIZE ? FULL_MAX_WIDTH : width;
        cmd.add("-vf");
        // 不放大：宽度取 min(原图宽, 目标) 并取偶（偶数尺寸对编码器更友好）；高度 -2 保持比例并取偶
        cmd.add("scale=trunc(min(iw\\," + target + ")/2)*2:-2");
        cmd.add("-q:v");
        cmd.add("3");
        cmd.add(out.toString());
        try {
            Process process = new ProcessBuilder(cmd)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            boolean finished = process.waitFor(20, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return false;
            }
            return process.exitValue() == 0 && Files.size(out) > 0;
        } catch (Exception e) {
            log.debug("ffmpeg 抽帧失败: {} ({})", file, e.getMessage());
            return false;
        }
    }

    public boolean ffmpegAvailable() {
        Boolean available = ffmpegAvailable;
        if (available == null) {
            synchronized (this) {
                available = ffmpegAvailable;
                if (available == null) {
                    available = probeFfmpeg();
                    ffmpegAvailable = available;
                    if (!available) {
                        log.warn("ffmpeg 不可用（webpan.ffmpeg-path={}），缩略图将不可用",
                                props.ffmpegPath());
                    }
                }
            }
        }
        return available;
    }

    private boolean probeFfmpeg() {
        String path = props.ffmpegPath();
        if (path == null || path.isBlank()) {
            return false;
        }
        try {
            Process process = new ProcessBuilder(path, "-version")
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            return process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static String hashOf(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
