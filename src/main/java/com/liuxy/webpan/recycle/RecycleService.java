package com.liuxy.webpan.recycle;

import com.liuxy.webpan.album.MediaScanner;
import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.config.WebpanProperties;
import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.mount.MountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 回收站：删除改为移入 data/recycle，支持还原与彻底删除，到期自动清理。
 */
@Service
public class RecycleService {

    private static final Logger log = LoggerFactory.getLogger(RecycleService.class);

    private final WebpanProperties props;
    private final RecycleItemRepository repository;
    private final MountRepository mountRepository;
    private final MediaScanner mediaScanner;
    private final Path root;

    public RecycleService(WebpanProperties props, RecycleItemRepository repository,
                          MountRepository mountRepository, MediaScanner mediaScanner) throws IOException {
        this.props = props;
        this.repository = repository;
        this.mountRepository = mountRepository;
        this.mediaScanner = mediaScanner;
        this.root = props.recyclePath();
        Files.createDirectories(root);
    }

    public record RecycleDto(Long id, String name, String originalPath, boolean directory,
                             long size, LocalDateTime deletedAt, LocalDateTime expireAt) {
    }

    public List<RecycleDto> list() {
        Map<Long, Mount> mounts = new HashMap<>();
        for (Mount mount : mountRepository.findAll()) {
            mounts.put(mount.getId(), mount);
        }
        return repository.findAllByOrderByDeletedAtDesc().stream().map(item -> {
            Mount mount = mounts.get(item.getMountId());
            String original = mount != null
                    ? mount.getVirtualPath() + ("/".equals(item.getRelPath()) ? "" : item.getRelPath())
                    : item.getRelPath();
            return new RecycleDto(item.getId(), item.getName(), original, item.isDirectory(),
                    item.getSize(), item.getDeletedAt(),
                    item.getDeletedAt().plusDays(props.recycleRetentionDays()));
        }).toList();
    }

    /** 把物理文件/目录移入回收站并记录（由 FileService 调用） */
    public void moveToRecycle(Mount mount, String relPath, Path physical) {
        try {
            Path dir = root.resolve(UUID.randomUUID().toString());
            Files.createDirectories(dir);
            Path dest = dir.resolve(physical.getFileName().toString());
            Files.move(physical, dest);

            RecycleItem item = new RecycleItem();
            item.setMountId(mount.getId());
            item.setRelPath(relPath);
            item.setName(physical.getFileName().toString());
            item.setDirectory(Files.isDirectory(dest));
            item.setSize(sizeOf(dest));
            item.setDeletedAt(LocalDateTime.now());
            item.setRecyclePath(dir.getFileName() + "/" + dest.getFileName());
            repository.save(item);
            log.info("移入回收站: {} (mount={}, rel={})", physical, mount.getVirtualPath(), relPath);
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "移入回收站失败: " + e.getMessage());
        }
    }

    public void restore(long id) {
        RecycleItem item = repository.findById(id)
                .orElseThrow(() -> ApiException.notFound("回收站条目不存在"));
        Mount mount = mountRepository.findById(item.getMountId())
                .orElseThrow(() -> ApiException.badRequest("原挂载已被删除，无法还原"));
        Path src = root.resolve(item.getRecyclePath());
        if (!Files.exists(src)) {
            repository.delete(item);
            throw ApiException.notFound("回收站中的文件已丢失，记录已清理");
        }
        Path mountRoot = Path.of(mount.getPhysicalPath()).toAbsolutePath().normalize();
        String rel = item.getRelPath().startsWith("/") ? item.getRelPath().substring(1) : item.getRelPath();
        Path target = mountRoot.resolve(rel).normalize();
        if (!target.startsWith(mountRoot)) {
            throw ApiException.badRequest("非法路径");
        }
        try {
            Files.createDirectories(target.getParent());
            Path finalTarget = uniqueTarget(target.getParent(), target.getFileName().toString());
            Files.move(src, finalTarget);
            Files.deleteIfExists(src.getParent());
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "还原失败: " + e.getMessage());
        }
        repository.delete(item);
        if (mount.isAlbumEnabled()) {
            mediaScanner.scanAsync(mount.getId());
        }
        log.info("从回收站还原: {}", target);
    }

    public void purge(long id) {
        RecycleItem item = repository.findById(id)
                .orElseThrow(() -> ApiException.notFound("回收站条目不存在"));
        deletePhysical(item);
        repository.delete(item);
    }

    public void purgeAll() {
        for (RecycleItem item : repository.findAll()) {
            deletePhysical(item);
            repository.delete(item);
        }
        log.info("回收站已清空");
    }

    /** 每天 03:30 清理超过保留期的条目 */
    @Scheduled(cron = "0 30 3 * * *")
    public void cleanupExpired() {
        LocalDateTime threshold = LocalDateTime.now().minusDays(props.recycleRetentionDays());
        List<RecycleItem> expired = repository.findByDeletedAtBefore(threshold);
        for (RecycleItem item : expired) {
            deletePhysical(item);
            repository.delete(item);
            log.info("回收站到期清理: {}", item.getName());
        }
    }

    private void deletePhysical(RecycleItem item) {
        Path path = root.resolve(item.getRecyclePath());
        try {
            if (Files.isDirectory(path)) {
                List<Path> paths;
                try (Stream<Path> stream = Files.walk(path)) {
                    paths = stream.sorted(Comparator.reverseOrder()).toList();
                }
                for (Path p : paths) {
                    Files.deleteIfExists(p);
                }
            } else {
                Files.deleteIfExists(path);
            }
            Files.deleteIfExists(path.getParent());
        } catch (IOException e) {
            log.warn("删除回收站文件失败: {} ({})", path, e.getMessage());
        }
    }

    private static long sizeOf(Path path) {
        if (Files.isRegularFile(path)) {
            try {
                return Files.size(path);
            } catch (IOException e) {
                return 0;
            }
        }
        try (Stream<Path> stream = Files.walk(path)) {
            return stream.filter(Files::isRegularFile).mapToLong(p -> {
                try {
                    return Files.size(p);
                } catch (IOException e) {
                    return 0;
                }
            }).sum();
        } catch (IOException e) {
            return 0;
        }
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
}
