package com.liuxy.webpan.album;

import com.liuxy.webpan.config.WebpanProperties;
import com.liuxy.webpan.fs.MediaTypes;
import com.liuxy.webpan.media.ThumbnailService;
import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.mount.MountRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 相册扫描器：遍历挂载目录，提取拍摄时间等信息增量入库。
 * 单线程扫描避免多个挂载同时扫描造成磁盘抖动；扫描完成后可选预生成缩略图。
 */
@Service
public class MediaScanner {

    private static final Logger log = LoggerFactory.getLogger(MediaScanner.class);

    private static final int SAVE_BATCH = 100;

    private final MountRepository mountRepository;
    private final MediaItemRepository mediaItemRepository;
    private final MediaMetadataReader metadataReader;
    private final ThumbnailService thumbnailService;
    private final WebpanProperties props;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "album-scanner");
        t.setDaemon(true);
        return t;
    });

    /** 预生成缩略图的独立线程池（2 并发），不阻塞扫描队列 */
    private final ExecutorService thumbnailExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "album-pregenerate");
        t.setDaemon(true);
        return t;
    });

    private final ConcurrentHashMap<Long, ScanStatus> states = new ConcurrentHashMap<>();
    private final Set<Long> running = ConcurrentHashMap.newKeySet();

    public MediaScanner(MountRepository mountRepository, MediaItemRepository mediaItemRepository,
                        MediaMetadataReader metadataReader, ThumbnailService thumbnailService,
                        WebpanProperties props) {
        this.mountRepository = mountRepository;
        this.mediaItemRepository = mediaItemRepository;
        this.metadataReader = metadataReader;
        this.thumbnailService = thumbnailService;
        this.props = props;
    }

    public record ScanStatus(Long mountId, int total, int processed, String phase,
                             LocalDateTime startedAt, LocalDateTime finishedAt) {

        public static ScanStatus idle(Long mountId) {
            return new ScanStatus(mountId, 0, 0, "idle", null, null);
        }
    }

    public ScanStatus status(long mountId) {
        return states.getOrDefault(mountId, ScanStatus.idle(mountId));
    }

    public boolean isRunning(long mountId) {
        return running.contains(mountId);
    }

    /** 异步触发扫描；已在扫描中则返回 false */
    public boolean scanAsync(long mountId) {
        if (!running.add(mountId)) {
            return false;
        }
        states.put(mountId, new ScanStatus(mountId, 0, 0, "starting", LocalDateTime.now(), null));
        executor.submit(() -> {
            try {
                doScan(mountId);
            } catch (Exception e) {
                log.error("扫描相册失败, mountId={}", mountId, e);
                ScanStatus s = status(mountId);
                states.put(mountId, new ScanStatus(mountId, s.total(), s.processed(), "failed",
                        s.startedAt(), LocalDateTime.now()));
            } finally {
                running.remove(mountId);
            }
        });
        return true;
    }

    private void doScan(long mountId) throws IOException {
        Mount mount = mountRepository.findById(mountId).orElse(null);
        if (mount == null) {
            states.put(mountId, new ScanStatus(mountId, 0, 0, "failed", LocalDateTime.now(), LocalDateTime.now()));
            return;
        }
        Path root = Path.of(mount.getPhysicalPath()).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            log.warn("挂载目录不存在, mountId={}, path={}", mountId, root);
            states.put(mountId, new ScanStatus(mountId, 0, 0, "failed", LocalDateTime.now(), LocalDateTime.now()));
            return;
        }

        // 1. 收集媒体文件（相册只收图片与视频）
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (!dir.equals(root) && isSkippedDir(dir.getFileName().toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) {
                    String kind = MediaTypes.kind(file.getFileName().toString());
                    if ("image".equals(kind) || "video".equals(kind)) {
                        files.add(file);
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });

        int total = files.size();
        LocalDateTime startedAt = status(mountId).startedAt() != null ? status(mountId).startedAt() : LocalDateTime.now();
        states.put(mountId, new ScanStatus(mountId, total, 0, "scanning", startedAt, null));
        log.info("开始扫描相册: {} ({}) 共 {} 个媒体文件", mount.getName(), root, total);

        // 2. 逐个比对入库
        String runId = UUID.randomUUID().toString();
        int processed = 0;
        List<MediaItem> batch = new ArrayList<>(SAVE_BATCH);
        List<MediaItem> changed = new ArrayList<>();
        for (Path file : files) {
            processed++;
            try {
                ItemResult result = buildItem(mountId, root, file, runId);
                if (result.item() != null) {
                    batch.add(result.item());
                    if (result.changed()) {
                        changed.add(result.item());
                    }
                }
            } catch (Exception e) {
                log.debug("处理媒体文件失败: {} ({})", file, e.getMessage());
            }
            if (batch.size() >= SAVE_BATCH) {
                mediaItemRepository.saveAll(batch);
                batch.clear();
            }
            if (processed % 10 == 0 || processed == total) {
                states.put(mountId, new ScanStatus(mountId, total, processed, "scanning", startedAt, null));
            }
        }
        if (!batch.isEmpty()) {
            mediaItemRepository.saveAll(batch);
        }

        // 3. 清理已不存在的文件记录
        int removed = mediaItemRepository.deleteStale(mountId, runId);

        // 4. 更新扫描时间
        mount.setLastScanAt(LocalDateTime.now());
        mountRepository.save(mount);

        states.put(mountId, new ScanStatus(mountId, total, processed, "completed", startedAt, LocalDateTime.now()));
        log.info("相册扫描完成: {} 共 {} 个文件, 新增/变更 {}, 清理 {} 条记录",
                mount.getName(), total, changed.size(), removed);

        // 5. 预生成缩略图（仅本次新增/变更的条目）
        if (props.albumPregenerateThumbnails() && !changed.isEmpty()) {
            pregenerateThumbnails(mount, changed);
        }
    }

    private void pregenerateThumbnails(Mount mount, List<MediaItem> items) {
        List<String> virtualPaths = new ArrayList<>(items.size());
        for (MediaItem item : items) {
            virtualPaths.add(mount.getVirtualPath() + ("/".equals(item.getRelPath()) ? "" : item.getRelPath()));
        }
        log.info("预生成缩略图: {} 共 {} 项", mount.getName(), virtualPaths.size());
        for (String virtualPath : virtualPaths) {
            thumbnailExecutor.submit(() -> {
                try {
                    thumbnailService.thumbnail(virtualPath, 400);
                } catch (Exception ignored) {
                    // 某些文件无法生成缩略图（格式不支持等），跳过
                }
            });
        }
    }

    private record ItemResult(MediaItem item, boolean changed) {
    }

    private ItemResult buildItem(long mountId, Path root, Path file, String runId) throws IOException {
        String rel = "/" + root.relativize(file).toString().replace('\\', '/');
        long size = Files.size(file);
        LocalDateTime modified = LocalDateTime.ofInstant(
                Files.getLastModifiedTime(file).toInstant(), ZoneId.systemDefault());

        MediaItem item = mediaItemRepository.findByMountIdAndRelPath(mountId, rel).orElse(null);
        if (item != null && item.getFileSize() == size && Objects.equals(item.getFileModified(), modified)
                && item.getTakenAt() != null) {
            item.setScanRun(runId);
            return new ItemResult(item, false);
        }
        boolean creating = item == null;
        if (creating) {
            item = new MediaItem();
            item.setMountId(mountId);
            item.setRelPath(rel);
        }
        String name = file.getFileName().toString();
        String kind = MediaTypes.kind(name);
        item.setName(name);
        item.setKind(kind);
        item.setMimeType(MediaTypes.mime(name));
        item.setFileSize(size);
        item.setFileModified(modified);
        MediaMetadataReader.Meta meta = metadataReader.read(file, kind, modified);
        item.setTakenAt(meta.takenAt());
        item.setTakenSource(meta.source());
        item.setWidth(meta.width());
        item.setHeight(meta.height());
        item.setDurationMs(meta.durationMs());
        item.setScanRun(runId);
        return new ItemResult(item, true);
    }

    private static boolean isSkippedDir(String name) {
        if (name.isEmpty()) {
            return false;
        }
        char c = name.charAt(0);
        if (c == '.' || c == '@' || c == '#' || c == '$') {
            return true;
        }
        return name.equalsIgnoreCase("System Volume Information")
                || name.equalsIgnoreCase("lost+found")
                || name.equalsIgnoreCase("recycler");
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
        thumbnailExecutor.shutdownNow();
    }
}
