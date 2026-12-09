package com.liuxy.webpan.media;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifDirectoryBase;
import com.drew.metadata.exif.ExifSubIFDDirectory;
import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.config.WebpanProperties;
import com.liuxy.webpan.fs.MediaTypes;
import com.liuxy.webpan.storage.VirtualPathResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 缩略图服务：图片用 ImageIO 缩放（含 EXIF 方向校正），
 * 视频与 ImageIO 不支持的格式（HEIC/AVIF 等）用 ffmpeg 抽帧；
 * GraalVM native image 不支持 AWT，ImageIO 不可用，图片也统一走 ffmpeg。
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
    /**
     * 失败负缓存有效期。坏文件/不支持的格式若不记失败，每次请求都会重新尝试，
     * 走 ffmpeg 的单次最长可达 40s（两次超时）；到期后重试一次，
     * 给挂载恢复、安装 ffmpeg 等情况留出机会。
     */
    private static final long FAILURE_TTL_MS = TimeUnit.HOURS.toMillis(6);
    /** JPEG 降采样倍率上限（DCT 格式的安全范围，也足够控制内存） */
    private static final int MAX_SUBSAMPLING = 16;
    /**
     * GraalVM native image 不支持 AWT：Toolkit.getDefaultToolkit() 被替换为不存在的存根，
     * ImageIO 的静态初始化链会触达它，必然失败（NoSuchMethodError），故 native 下直接禁用。
     */
    private static final boolean NATIVE_IMAGE =
            System.getProperty("org.graalvm.nativeimage.imagecode") != null;

    private final VirtualPathResolver resolver;
    private final WebpanProperties props;
    private final Path cacheDir;
    /** 限制并发生成数量，避免大量照片首屏同时解码/抽帧打满 CPU */
    private final Semaphore generatePermits;
    private volatile Boolean ffmpegAvailable;
    /** ImageIO 不可用时固定回退 ffmpeg */
    private volatile boolean imageIoBroken;
    /** 并发首屏只打印一次告警 */
    private final AtomicBoolean imageIoWarned = new AtomicBoolean();

    public ThumbnailService(VirtualPathResolver resolver, WebpanProperties props) throws IOException {
        this.resolver = resolver;
        this.props = props;
        this.cacheDir = props.thumbnailsPath();
        this.generatePermits = new Semaphore(Math.max(1, props.thumbnailConcurrency()));
        this.imageIoBroken = NATIVE_IMAGE;
        if (NATIVE_IMAGE) {
            log.info("native image 不支持 AWT/ImageIO，图片缩略图使用 ffmpeg 生成");
        }
        Files.createDirectories(cacheDir);
    }

    /** 返回缓存后的缩略图文件路径 */
    public Path thumbnail(String virtualPath, int width) {
        return thumbnail(virtualPath, width, null);
    }

    /**
     * @param knownOrientation 扫描阶段已从 EXIF 读到的方向（1-8），传入可省一次元数据解析；
     *                         为空时回退到仍从文件读。方向不参与缓存键（输出一律是转正的图）。
     */
    public Path thumbnail(String virtualPath, int width, Integer knownOrientation) {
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
            Result result = generate(file, kind, tmp, w, knownOrientation);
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

    /** 归一到固定宽度档位，兼做上下限限制 */
    private static int bucket(int width) {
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

    private Result generate(Path file, String kind, Path out, int width, Integer knownOrientation) {
        boolean attempted = false;
        if ("image".equals(kind)) {
            Result result = generateFromImage(file, out, width, knownOrientation);
            if (result == Result.DONE) {
                return Result.DONE;
            }
            attempted = result == Result.FAILED;
        }
        if (!ffmpegAvailable()) {
            return attempted ? Result.FAILED : Result.UNAVAILABLE;
        }
        // 视频尝试在 1 秒处抽帧，失败则取第一帧；图片直接解码（无需 seek）
        return generateWithFfmpeg(file, out, width, "video".equals(kind)) ? Result.DONE : Result.FAILED;
    }

    private Result generateFromImage(Path file, Path out, int width, Integer knownOrientation) {
        if (imageIoBroken) {
            return Result.UNAVAILABLE;   // ImageIO 不可用，直接交给 ffmpeg
        }
        try (ImageInputStream iis = ImageIO.createImageInputStream(file.toFile())) {
            if (iis == null) {
                return Result.FAILED;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) {
                return Result.UNAVAILABLE;   // ImageIO 无对应解码器，交给 ffmpeg
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, true, true);
                BufferedImage image = readSubsampled(reader, width);
                if (image == null) {
                    return Result.FAILED;
                }
                int orientation = knownOrientation != null && knownOrientation >= 1 && knownOrientation <= 8
                        ? knownOrientation : readOrientation(file);   // 数据库里已知的方向优先
                return writeJpeg(scale(image, width, orientation), out) ? Result.DONE : Result.FAILED;
            } finally {
                reader.dispose();
            }
        } catch (LinkageError e) {
            // JVM 模式下的偶发 LinkageError（如本地库缺失）也在此兜底
            imageIoBroken = true;
            if (imageIoWarned.compareAndSet(false, true)) {
                log.warn("ImageIO 不可用，图片缩略图改走 ffmpeg: {}", e.toString());
            }
            return Result.UNAVAILABLE;
        } catch (Exception e) {
            log.debug("图片缩略图生成失败: {} ({})", file, e.getMessage());
            return Result.FAILED;
        }
    }

    /**
     * 整数倍降采样解码：JPEG 只需解出 1/ss 的像素。
     * 全解一张 6000x4000 约要 90MB 位图，降到 1/10 后不到 1MB，
     * 首屏并发 4 路时这是内存与 GC 压力的主要米头。
     */
    private static BufferedImage readSubsampled(ImageReader reader, int width) throws IOException {
        int ss = 1;
        try {
            int srcW = reader.getWidth(0);
            int srcH = reader.getHeight(0);
            // 两轴都保留 >= width，旋转方向（orientation 6/8）也不会缩小到目标以下
            ss = Math.max(1, Math.min(MAX_SUBSAMPLING, Math.min(srcW / width, srcH / width)));
        } catch (Exception ignored) {
            ss = 1;
        }
        ImageReadParam param = reader.getDefaultReadParam();
        if (ss > 1) {
            try {
                param.setSourceSubsampling(ss, ss, 0, 0);
            } catch (UnsupportedOperationException | IllegalArgumentException ignored) {
                // 该解码器不支持降采样，回到全尺寸读取
                param = reader.getDefaultReadParam();
            }
        }
        return reader.read(0, param);
    }

    private static int readOrientation(Path file) {
        try {
            Metadata metadata = ImageMetadataReader.readMetadata(file.toFile());
            ExifSubIFDDirectory exif = metadata.getFirstDirectoryOfType(ExifSubIFDDirectory.class);
            if (exif != null) {
                Integer orientation = exif.getInteger(ExifDirectoryBase.TAG_ORIENTATION);
                if (orientation != null) {
                    return orientation;
                }
            }
        } catch (Exception ignored) {
            // 元数据读取失败按默认方向处理
        }
        return 1;
    }

    private static BufferedImage scale(BufferedImage src, int maxWidth, int orientation) {
        boolean swapped = orientation == 6 || orientation == 8;
        double scale = Math.min(1.0, maxWidth / (double) src.getWidth());
        int w = Math.max(1, (int) Math.round(src.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(src.getHeight() * scale));
        int outW = swapped ? h : w;
        int outH = swapped ? w : h;
        BufferedImage dst = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dst.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, outW, outH);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        if (swapped) {
            g.translate(outW, 0);
            g.rotate(Math.PI / 2);
        } else if (orientation == 3) {
            g.translate(w, h);
            g.rotate(Math.PI);
        }
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return dst;
    }

    private static boolean writeJpeg(BufferedImage image, Path out) {
        try {
            ImageWriter writer = ImageIO.getImageWritersByFormatName("jpg").next();
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(0.85f);
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(out.toFile())) {
                writer.setOutput(ios);
                writer.write(null, new IIOImage(image, null, null), param);
            } finally {
                writer.dispose();
            }
            return Files.size(out) > 0;
        } catch (Exception e) {
            log.debug("写入缩略图失败: {}", e.getMessage());
            return false;
        }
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
        cmd.add("-vf");
        cmd.add("scale=" + width + ":-2");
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
                        log.warn("ffmpeg 不可用（webpan.ffmpeg-path={}），视频与 HEIC 缩略图将不可用",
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
