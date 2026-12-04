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
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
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
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 缩略图服务：图片用 ImageIO 缩放（含 EXIF 方向校正），
 * 视频与 ImageIO 不支持的格式（HEIC/AVIF 等）用 ffmpeg 抽帧。
 * 生成结果按 路径+大小+修改时间+宽度 哈希缓存在数据目录。
 */
@Service
public class ThumbnailService {

    private static final Logger log = LoggerFactory.getLogger(ThumbnailService.class);

    private final VirtualPathResolver resolver;
    private final WebpanProperties props;
    private final Path cacheDir;
    /** 限制并发生成数量，避免大量照片首屏同时解码/抽帧打满 CPU */
    private final Semaphore generatePermits;
    private volatile Boolean ffmpegAvailable;

    public ThumbnailService(VirtualPathResolver resolver, WebpanProperties props) throws IOException {
        this.resolver = resolver;
        this.props = props;
        this.cacheDir = props.thumbnailsPath();
        this.generatePermits = new Semaphore(Math.max(1, props.thumbnailConcurrency()));
        Files.createDirectories(cacheDir);
    }

    /** 返回缓存后的缩略图文件路径 */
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
        int w = Math.max(64, Math.min(width <= 0 ? 400 : width, 1600));

        String hash;
        try {
            hash = hashOf(virtualPath + "|" + Files.size(file) + "|" + Files.getLastModifiedTime(file).toMillis() + "|" + w);
        } catch (IOException e) {
            throw ApiException.notFound("文件不可访问");
        }
        Path cached = cacheDir.resolve(hash.substring(0, 2)).resolve(hash + ".jpg");
        if (Files.isRegularFile(cached)) {
            return cached;
        }

        Path tmp;
        try {
            tmp = Files.createTempFile(cacheDir, "thumb-", ".jpg");
        } catch (IOException e) {
            throw ApiException.notFound("无法创建缩略图缓存");
        }
        generatePermits.acquireUninterruptibly();
        try {
            boolean ok = false;
            if ("image".equals(kind)) {
                ok = generateFromImage(file, tmp, w);
            }
            if (!ok) {
                ok = generateWithFfmpeg(file, tmp, w);
            }
            if (!ok) {
                throw ApiException.notFound("无法生成缩略图");
            }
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
        } finally {
            generatePermits.release();
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // 临时文件清理失败不影响主流程
            }
        }
        return cached;
    }

    private boolean generateFromImage(Path file, Path out, int width) {
        try {
            BufferedImage image = ImageIO.read(file.toFile());
            if (image == null) {
                return false;
            }
            int orientation = readOrientation(file);
            BufferedImage scaled = scale(image, width, orientation);
            return writeJpeg(scaled, out);
        } catch (Exception e) {
            log.debug("图片缩略图生成失败: {} ({})", file, e.getMessage());
            return false;
        }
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

    private boolean generateWithFfmpeg(Path file, Path out, int width) {
        if (!ffmpegAvailable()) {
            return false;
        }
        // 视频尝试在 1 秒处抽帧，失败则取第一帧
        return runFfmpeg(file, out, width, true) || runFfmpeg(file, out, width, false);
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
