package com.liuxy.webpan.media;

import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.fs.MediaTypes;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

/**
 * 图片“查看原图”用的响应组装。
 * <p>
 * 扩展名会骗人（本库 14 个 .png 实为 HEIC、1 个 .jpg 也是），而 Chromium / Firefox 不解 HEIC 与 TIFF，
 * 直接把原文件丢给 {@code <img>} 就是一片空白——缩略图正常是因为它走 ffmpeg（按内容嗅探格式）。
 * 这里按文件真实格式决定：能原生显示就原样输出，不能就让 ffmpeg 转一档全尺寸 JPEG，
 * 原始文件仍然可以通过下载接口取回。
 */
@Service
public class ImagePreviewService {

    /** 查看结果缓存 10 分钟，配合 ETag 复验：文件被替换后最多 10 分钟就能看到新内容 */
    private static final CacheControl CACHE =
            CacheControl.maxAge(Duration.ofMinutes(10)).cachePrivate().mustRevalidate();

    private final ThumbnailService thumbnailService;

    public ImagePreviewService(ThumbnailService thumbnailService) {
        this.thumbnailService = thumbnailService;
    }

    /**
     * @param physical    原文件
     * @param virtualPath 缩略图服务用的虚拟路径（分享场景是拼出来的虚拟路径）
     * @param ifNoneMatch 请求头 If-None-Match，可为 null
     */
    public ResponseEntity<Resource> view(Path physical, String virtualPath, String ifNoneMatch) {
        if (!Files.isRegularFile(physical)) {
            throw ApiException.notFound("文件不存在");
        }
        String etag = etagOf(physical);
        if (etag != null && etag.equals(stripQuotes(ifNoneMatch))) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(quoted(etag)).build();
        }

        String name = physical.getFileName().toString();
        String sniffed = MediaTypes.sniffMime(physical);
        String mime = sniffed != null ? sniffed : MediaTypes.mime(name);
        boolean image = "image".equals(MediaTypes.kindOfMime(mime)) || "image".equals(MediaTypes.kind(name));

        if (image && !MediaTypes.browserDecodableImage(mime)) {
            Path jpeg = thumbnailService.thumbnail(virtualPath, ThumbnailService.FULL_SIZE);
            return okWithEtag(etag, MediaType.IMAGE_JPEG).body(new FileSystemResource(jpeg));
        }
        return okWithEtag(etag, safeType(mime)).body(new FileSystemResource(physical));
    }

    /** 200 响应：有 ETag 才设置（文件属性读不到时不写空值） */
    private static ResponseEntity.BodyBuilder okWithEtag(String etag, MediaType type) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .contentType(type)
                .cacheControl(CACHE);
        if (etag != null) {
            builder.eTag(quoted(etag));
        }
        return builder;
    }

    /**
     * 文件名 + 尺寸 + 修改时间的 MD5（32 位 hex）。
     * 不能把文件名原样放进 ETag：响应头必须是 ISO-8859-1 可表示字符，
     * 中文文件名会让 Tomcat 判定头非法并直接丢弃（同时每次请求打一条 WARN 堆栈）。
     */
    private static String etagOf(Path file) {
        try {
            String seed = file.getFileName() + "|" + Files.size(file) + "|"
                    + Files.getLastModifiedTime(file).toMillis();
            MessageDigest digest = MessageDigest.getInstance("MD5");
            return HexFormat.of().formatHex(digest.digest(seed.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException | NoSuchAlgorithmException e) {
            return null;
        }
    }

    private static MediaType safeType(String mime) {
        try {
            return MediaType.parseMediaType(mime);
        } catch (Exception e) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    private static String quoted(String etag) {
        return etag == null ? null : "\"" + etag + "\"";
    }

    private static String stripQuotes(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("W/")) {
            trimmed = trimmed.substring(2);
        }
        return trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")
                ? trimmed.substring(1, trimmed.length() - 1) : trimmed;
    }
}
