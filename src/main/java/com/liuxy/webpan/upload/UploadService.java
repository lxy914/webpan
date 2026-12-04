package com.liuxy.webpan.upload;

import com.liuxy.webpan.album.MediaScanner;
import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.config.WebpanProperties;
import com.liuxy.webpan.fs.FileService;
import com.liuxy.webpan.fs.MediaTypes;
import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.storage.VirtualPathResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 分块上传：init -> chunk xN -> complete。
 * 断点续传：同一目录、同名、同大小的未完成会话在 24 小时内可继续。
 */
@Service
public class UploadService {

    private static final Logger log = LoggerFactory.getLogger(UploadService.class);

    private final WebpanProperties props;
    private final UploadSessionRepository repository;
    private final VirtualPathResolver resolver;
    private final MediaScanner mediaScanner;
    private final Path root;

    public UploadService(WebpanProperties props, UploadSessionRepository repository,
                         VirtualPathResolver resolver, MediaScanner mediaScanner) throws IOException {
        this.props = props;
        this.repository = repository;
        this.resolver = resolver;
        this.mediaScanner = mediaScanner;
        this.root = props.uploadsPath();
        Files.createDirectories(root);
    }

    public record InitRequest(String path, String name, long size) {
    }

    public record InitResponse(String uploadId, long chunkSize, int totalChunks, List<Integer> uploaded) {
    }

    public InitResponse init(InitRequest request) {
        VirtualPathResolver.Resolved dir = resolveDir(request.path());
        String name = safeName(request.name());
        if (name == null) {
            throw ApiException.badRequest("文件名无效");
        }
        if (request.size() < 0) {
            throw ApiException.badRequest("文件大小无效");
        }
        long chunkSize = props.uploadChunkSize();
        int totalChunks = (int) Math.max(1, (request.size() + chunkSize - 1) / chunkSize);

        // 断点续传：查找 24 小时内同目录同名同大小的未完成会话
        UploadSession session = repository
                .findFirstByDirVirtualPathAndFileNameAndFileSizeAndCreatedAtAfterOrderByCreatedAtDesc(
                        VirtualPathResolver.normalize(request.path()), name, request.size(),
                        LocalDateTime.now().minusHours(24))
                .orElse(null);
        if (session == null) {
            session = new UploadSession();
            session.setId(UUID.randomUUID().toString().replace("-", ""));
            session.setDirVirtualPath(VirtualPathResolver.normalize(request.path()));
            session.setFileName(name);
            session.setFileSize(request.size());
            session.setChunkSize(chunkSize);
            session.setTotalChunks(totalChunks);
            session.setCreatedAt(LocalDateTime.now());
            repository.save(session);
            log.info("创建上传会话: {} -> {} ({} bytes, {} chunks)", session.getId(), name, request.size(), totalChunks);
        }
        return new InitResponse(session.getId(), session.getChunkSize(), session.getTotalChunks(),
                uploadedIndexes(session.getId()));
    }

    public void saveChunk(String uploadId, int index, InputStream input) {
        UploadSession session = get(uploadId);
        if (index < 0 || index >= session.getTotalChunks()) {
            throw ApiException.badRequest("分块序号超出范围");
        }
        Path sessionDir = sessionDir(uploadId);
        try {
            Files.createDirectories(sessionDir);
            Path part = sessionDir.resolve(index + ".part");
            try (OutputStream out = Files.newOutputStream(part)) {
                long written = input.transferTo(out);
                if (written > session.getChunkSize() + 1024) {
                    Files.deleteIfExists(part);
                    throw ApiException.badRequest("分块大小超出限制");
                }
            }
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "保存分块失败: " + e.getMessage());
        }
    }

    public FileService.FileEntry complete(String uploadId) {
        UploadSession session = get(uploadId);
        Path sessionDir = sessionDir(uploadId);
        // 校验所有分块齐全
        for (int i = 0; i < session.getTotalChunks(); i++) {
            if (!Files.isRegularFile(sessionDir.resolve(i + ".part"))) {
                throw ApiException.badRequest("分块不完整，缺少第 " + i + " 块，请继续上传");
            }
        }
        VirtualPathResolver.Resolved dir = resolveDir(session.getDirVirtualPath());
        Path merged = sessionDir.resolve("merged.tmp");
        try (OutputStream out = Files.newOutputStream(merged)) {
            for (int i = 0; i < session.getTotalChunks(); i++) {
                Files.copy(sessionDir.resolve(i + ".part"), out);
            }
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "合并分块失败: " + e.getMessage());
        }

        Path target = uniqueTarget(dir.physical(), session.getFileName());
        resolver.assertInside(resolver.toRoot(dir.mount()), target);
        try {
            try {
                Files.move(merged, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(merged, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "写入目标文件失败: " + e.getMessage());
        } finally {
            deleteQuietly(sessionDir);
            repository.delete(session);
        }

        if (dir.mount().isAlbumEnabled()) {
            mediaScanner.scanAsync(dir.mount().getId());
        }
        log.info("分块上传完成: {} -> {}", session.getFileName(), target);

        try {
            return new FileService.FileEntry(target.getFileName().toString(),
                    VirtualPathResolver.join(VirtualPathResolver.normalize(session.getDirVirtualPath()),
                            target.getFileName().toString()),
                    false, Files.size(target),
                    LocalDateTime.ofInstant(Files.getLastModifiedTime(target).toInstant(), ZoneId.systemDefault()),
                    MediaTypes.mime(target.getFileName().toString()),
                    MediaTypes.kind(target.getFileName().toString()));
        } catch (IOException e) {
            throw ApiException.notFound("文件已写入但读取状态失败");
        }
    }

    public void cancel(String uploadId) {
        UploadSession session = repository.findById(uploadId).orElse(null);
        if (session != null) {
            deleteQuietly(sessionDir(uploadId));
            repository.delete(session);
        }
    }

    /** 每小时清理 24 小时前未完成的上传会话 */
    @Scheduled(fixedDelay = 3_600_000, initialDelay = 600_000)
    public void cleanupStale() {
        List<UploadSession> stale = repository.findByCreatedAtBefore(LocalDateTime.now().minusHours(24));
        for (UploadSession session : stale) {
            deleteQuietly(sessionDir(session.getId()));
            repository.delete(session);
            log.info("清理过期上传会话: {}", session.getId());
        }
    }

    private List<Integer> uploadedIndexes(String uploadId) {
        Path sessionDir = sessionDir(uploadId);
        if (!Files.isDirectory(sessionDir)) {
            return List.of();
        }
        List<Integer> indexes = new ArrayList<>();
        try (Stream<Path> stream = Files.list(sessionDir)) {
            stream.forEach(p -> {
                String name = p.getFileName().toString();
                if (name.endsWith(".part")) {
                    try {
                        indexes.add(Integer.parseInt(name.substring(0, name.length() - 5)));
                    } catch (NumberFormatException ignored) {
                        // 忽略异常文件名
                    }
                }
            });
        } catch (IOException ignored) {
            // 目录不可读时按无已完成分块处理
        }
        indexes.sort(Comparator.naturalOrder());
        return indexes;
    }

    private UploadSession get(String uploadId) {
        if (uploadId == null || uploadId.isBlank()) {
            throw ApiException.badRequest("缺少上传会话 ID");
        }
        return repository.findById(uploadId)
                .orElseThrow(() -> ApiException.notFound("上传会话不存在或已过期"));
    }

    private Path sessionDir(String uploadId) {
        return root.resolve(uploadId);
    }

    private VirtualPathResolver.Resolved resolveDir(String vp) {
        VirtualPathResolver.Resolved resolved = resolver.resolve(vp);
        if (!Files.isDirectory(resolved.physical())) {
            throw ApiException.badRequest("目标不是目录: " + vp);
        }
        return resolved;
    }

    private static String safeName(String original) {
        if (original == null) {
            return null;
        }
        String cleaned = StringUtils.cleanPath(original);
        int idx = cleaned.lastIndexOf('/');
        String name = idx >= 0 ? cleaned.substring(idx + 1) : cleaned;
        if (name.isBlank() || name.equals(".") || name.equals("..")) {
            return null;
        }
        if (name.chars().anyMatch(c -> c < 32 || "<>:\"/\\|?*".indexOf(c) >= 0)) {
            return null;
        }
        return name;
    }

    private static Path uniqueTarget(Path dir, String name) {
        Path target = dir.resolve(name);
        if (!Files.exists(target)) {
            return target;
        }
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            Path candidate = dir.resolve(base + " (" + i + ")" + ext);
            if (!Files.exists(candidate)) {
                return candidate;
            }
        }
        throw new ApiException(HttpStatus.CONFLICT, "同名文件过多");
    }

    private static void deleteQuietly(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(dir)) {
            for (Path p : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            log.debug("清理上传临时目录失败: {} ({})", dir, e.getMessage());
        }
    }
}
