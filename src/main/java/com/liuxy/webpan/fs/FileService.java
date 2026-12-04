package com.liuxy.webpan.fs;

import com.liuxy.webpan.album.MediaItemRepository;
import com.liuxy.webpan.album.MediaScanner;
import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.storage.VirtualPathResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * 虚拟目录之上的文件操作：列表、上传、下载、重命名、移动、删除。
 * 所有操作都经过挂载点解析与越界校验。
 */
@Service
public class FileService {

    private static final Logger log = LoggerFactory.getLogger(FileService.class);

    private final VirtualPathResolver resolver;
    private final MediaItemRepository mediaItemRepository;
    private final MediaScanner mediaScanner;

    public FileService(VirtualPathResolver resolver, MediaItemRepository mediaItemRepository,
                       MediaScanner mediaScanner) {
        this.resolver = resolver;
        this.mediaItemRepository = mediaItemRepository;
        this.mediaScanner = mediaScanner;
    }

    public record FileEntry(String name, String path, boolean directory, long size,
                            LocalDateTime modified, String mimeType, String kind) {
    }

    public record EntryList(String path, String mountName, String mountPath, List<FileEntry> entries) {
    }

    public EntryList list(String virtualPath, boolean showHidden) {
        String vp = VirtualPathResolver.normalize(virtualPath);
        if ("/".equals(vp)) {
            List<FileEntry> entries = resolver.mounts().stream()
                    .map(m -> new FileEntry(m.getName(), m.getVirtualPath(), true, 0,
                            m.getCreatedAt(), null, null))
                    .toList();
            return new EntryList("/", "网盘", null, entries);
        }
        VirtualPathResolver.Resolved resolved = resolver.resolve(vp);
        Path dir = resolved.physical();
        if (!Files.isDirectory(dir)) {
            throw ApiException.badRequest("不是目录: " + vp);
        }
        List<FileEntry> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(p -> showHidden || !p.getFileName().toString().startsWith("."))
                    .map(p -> toEntry(vp, p))
                    .forEach(entries::add);
        } catch (IOException e) {
            throw ApiException.notFound("目录不可读: " + vp);
        }
        Collator collator = Collator.getInstance(Locale.CHINA);
        entries.sort(Comparator.comparing(FileEntry::directory, Comparator.reverseOrder())
                .thenComparing(FileEntry::name, collator::compare));
        return new EntryList(vp, resolved.mount().getName(), resolved.mount().getVirtualPath(), entries);
    }

    public FileEntry stat(String virtualPath) {
        String vp = VirtualPathResolver.normalize(virtualPath);
        VirtualPathResolver.Resolved resolved = resolver.resolve(vp);
        return toEntry(VirtualPathResolver.normalize(parentOf(vp)), resolved.physical());
    }

    private FileEntry toEntry(String parentVp, Path file) {
        String name = file.getFileName().toString();
        try {
            boolean directory = Files.isDirectory(file);
            long size = directory ? 0 : Files.size(file);
            LocalDateTime modified = LocalDateTime.ofInstant(
                    Files.getLastModifiedTime(file).toInstant(), ZoneId.systemDefault());
            String kind = directory ? null : MediaTypes.kind(name);
            String mime = directory ? null : MediaTypes.mime(name);
            return new FileEntry(name, VirtualPathResolver.join(parentVp, name), directory, size, modified, mime, kind);
        } catch (IOException e) {
            throw ApiException.notFound("文件不可访问: " + name);
        }
    }

    /** 删除文件或目录（目录递归删除），同步清理相册索引 */
    public void delete(String virtualPath) {
        VirtualPathResolver.Resolved resolved = resolver.resolve(virtualPath);
        if ("/".equals(resolved.relPath())) {
            throw ApiException.badRequest("不能删除挂载根目录");
        }
        Path target = resolved.physical();
        if (!Files.exists(target)) {
            throw ApiException.notFound("文件不存在");
        }
        try {
            if (Files.isDirectory(target)) {
                List<Path> paths;
                try (Stream<Path> stream = Files.walk(target)) {
                    paths = stream.sorted(Comparator.reverseOrder()).toList();
                }
                for (Path path : paths) {
                    Files.delete(path);
                }
            } else {
                Files.delete(target);
            }
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "删除失败: " + e.getMessage());
        }
        mediaItemRepository.deleteByPathOrChildren(resolved.mount().getId(),
                resolved.relPath(), resolved.relPath() + "/%");
        log.info("删除: {}", virtualPath);
    }

    public void mkdir(String parentVp, String name) {
        VirtualPathResolver.Resolved parent = resolveDir(parentVp);
        String safe = requireSafeName(name);
        Path target = parent.physical().resolve(safe).normalize();
        resolver.assertInside(resolver.toRoot(parent.mount()), target);
        if (Files.exists(target)) {
            throw new ApiException(HttpStatus.CONFLICT, "同名文件或目录已存在");
        }
        try {
            Files.createDirectory(target);
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "创建目录失败: " + e.getMessage());
        }
    }

    public FileEntry rename(String virtualPath, String newName) {
        String vp = VirtualPathResolver.normalize(virtualPath);
        VirtualPathResolver.Resolved resolved = resolver.resolve(vp);
        if ("/".equals(resolved.relPath())) {
            throw ApiException.badRequest("不能重命名挂载根目录");
        }
        Path source = resolved.physical();
        if (!Files.exists(source)) {
            throw ApiException.notFound("文件不存在");
        }
        String safe = requireSafeName(newName);
        Path target = source.resolveSibling(safe).normalize();
        resolver.assertInside(resolver.toRoot(resolved.mount()), target);
        if (Files.exists(target)) {
            throw new ApiException(HttpStatus.CONFLICT, "同名文件或目录已存在");
        }
        try {
            Files.move(source, target);
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "重命名失败: " + e.getMessage());
        }
        String newVp = VirtualPathResolver.join(parentOf(vp), safe);
        syncMediaRename(resolved, safe, target);
        return toEntry(parentOf(newVp), target);
    }

    /** 同挂载内移动文件/目录 */
    public void move(String virtualPath, String targetDirVp) {
        String vp = VirtualPathResolver.normalize(virtualPath);
        VirtualPathResolver.Resolved source = resolver.resolve(vp);
        VirtualPathResolver.Resolved targetDir = resolveDir(targetDirVp);
        if ("/".equals(source.relPath())) {
            throw ApiException.badRequest("不能移动挂载根目录");
        }
        Path src = source.physical();
        if (!Files.exists(src)) {
            throw ApiException.notFound("源文件不存在");
        }
        Path target = targetDir.physical().resolve(src.getFileName().toString()).normalize();
        resolver.assertInside(resolver.toRoot(targetDir.mount()), target);
        if (target.startsWith(src)) {
            throw ApiException.badRequest("不能移动到自身或子目录");
        }
        if (Files.exists(target)) {
            throw new ApiException(HttpStatus.CONFLICT, "目标位置已存在同名文件");
        }
        try {
            Files.move(src, target);
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "移动失败: " + e.getMessage());
        }
        boolean sameMount = source.mount().getId().equals(targetDir.mount().getId());
        if (sameMount) {
            String newRel = toRel(targetDir.mount(), target);
            if (Files.isDirectory(target)) {
                mediaItemRepository.updateChildren(source.mount().getId(),
                        newRel, source.relPath().length() + 1, source.relPath() + "/%");
            } else {
                mediaItemRepository.updateFile(source.mount().getId(), source.relPath(), newRel,
                        target.getFileName().toString());
            }
        } else {
            mediaItemRepository.deleteByPathOrChildren(source.mount().getId(),
                    source.relPath(), source.relPath() + "/%");
            if (targetDir.mount().isAlbumEnabled()) {
                mediaScanner.scanAsync(targetDir.mount().getId());
            }
        }
    }

    public int upload(String dirVp, MultipartFile[] files) {
        VirtualPathResolver.Resolved dir = resolveDir(dirVp);
        Path root = resolver.toRoot(dir.mount());
        int count = 0;
        for (MultipartFile file : files) {
            String name = safeName(file.getOriginalFilename());
            if (name == null) {
                continue;
            }
            Path target = uniqueTarget(dir.physical(), name);
            resolver.assertInside(root, target);
            try {
                file.transferTo(target);
                count++;
            } catch (IOException e) {
                throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "保存文件失败: " + name);
            }
        }
        if (count > 0 && dir.mount().isAlbumEnabled()) {
            // 增量扫描：已入库且未变化的文件会被跳过，只处理新文件
            mediaScanner.scanAsync(dir.mount().getId());
        }
        return count;
    }

    public VirtualPathResolver.Resolved resolveDir(String vp) {
        VirtualPathResolver.Resolved resolved = resolver.resolve(vp);
        if (!Files.isDirectory(resolved.physical())) {
            throw ApiException.badRequest("不是目录: " + vp);
        }
        return resolved;
    }

    private void syncMediaRename(VirtualPathResolver.Resolved resolved, String newName, Path target) {
        String oldRel = resolved.relPath();
        String newRel = toRel(resolved.mount(), target);
        try {
            if (Files.isDirectory(target)) {
                mediaItemRepository.updateChildren(resolved.mount().getId(),
                        newRel, oldRel.length() + 1, oldRel + "/%");
            } else {
                mediaItemRepository.updateFile(resolved.mount().getId(), oldRel, newRel, newName);
            }
        } catch (Exception e) {
            log.warn("同步相册索引失败(重命名): {}", e.getMessage());
        }
    }

    private String toRel(Mount mount, Path physical) {
        Path root = resolver.toRoot(mount);
        return "/" + root.relativize(physical.toAbsolutePath().normalize()).toString().replace('\\', '/');
    }

    private Path uniqueTarget(Path dir, String name) {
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
        return name;
    }

    private static String requireSafeName(String name) {
        String safe = safeName(name);
        if (safe == null) {
            throw ApiException.badRequest("名称不能为空");
        }
        if (safe.length() > 200) {
            throw ApiException.badRequest("名称过长");
        }
        if (safe.chars().anyMatch(c -> c < 32 || "<>:\"/\\|?*".indexOf(c) >= 0)) {
            throw ApiException.badRequest("名称包含非法字符");
        }
        return safe;
    }

    private static String parentOf(String vp) {
        int idx = vp.lastIndexOf('/');
        return idx <= 0 ? "/" : vp.substring(0, idx);
    }
}

