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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 相册扫描器：按目录指纹做增量扫描。
 *
 * <p>与"每轮全量遍历 + 逐文件查库比对"的做法不同，这里以目录为单位决策：
 * <ul>
 *   <li>扫描开始时一次性载入全部目录指纹（1 条 SELECT，目录数远小于文件数）；</li>
 *   <li>叶子目录（上次不含子目录）的 mtime 与指纹一致 → 整个目录不列出、不比对、不写库；</li>
 *   <li>含子目录的目录仍需列出以取得子目录 mtime，但 mtime + 条目数一致时跳过其中的文件比对；</li>
 *   <li>需要比对时只查该目录的 media_item 行（走 mount_id + parent_path 索引），
 *       新增才 INSERT、变更才 UPDATE、目录内缺失的才 DELETE，未变更条目一行 SQL 都不发；</li>
 *   <li>整个目录的写操作在一个事务内完成，目录指纹与媒体行同时生效，中途崩溃不会漏文件。</li>
 * </ul>
 * 因此"无变更的一轮扫描"= 载入指纹 + 少量 readdir + 零写入。
 *
 * <p>已知取舍：就地覆盖同名文件（只改文件 mtime、不改目录 mtime）不会被指纹发现，
 * 由周期性全量核对（{@code webpan.album-full-sweep-minutes}）或手动"全量重扫"兜底。
 */
@Service
public class MediaScanner {

    private static final Logger log = LoggerFactory.getLogger(MediaScanner.class);

    /** 递归深度上限，防御异常目录结构 */
    private static final int MAX_DEPTH = 64;
    /** IN 条件分块，避免超出 SQLite 变量数上限 */
    private static final int CHUNK = 400;
    /** 扫描进度日志的最小间隔：控制台能持续看到进展，又不刷屏 */
    private static final long PROGRESS_LOG_INTERVAL_MS = 3000;

    private final MountRepository mountRepository;
    private final MediaItemRepository mediaItemRepository;
    private final MediaDirStateRepository dirStateRepository;
    private final MediaMetadataReader metadataReader;
    private final ThumbnailService thumbnailService;
    private final WebpanProperties props;
    private final TransactionTemplate txTemplate;
    private final MediaIndexMigration migration;

    /** 单线程扫描，避免多个挂载同时扫描造成磁盘抖动 */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "album-scanner");
        t.setDaemon(true);
        return t;
    });

    /** 预生成缩略图的独立线程池：有界队列 + 低优先级，积压时丢弃任务（前端按需生成兜底） */
    private final ThreadPoolExecutor thumbnailExecutor = new ThreadPoolExecutor(2, 2,
            60L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(4096),
            r -> {
                Thread t = new Thread(r, "album-pregenerate");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            }, new ThreadPoolExecutor.DiscardPolicy());

    /**
     * 并行解析 EXIF/视频元数据：首轮上万张照片的瓶颈就是逐文件元数据读取，
     * 小规模线程池按批并行能明显缩短首次扫描等待；SQLite 写入仍由扫描线程单线程完成。
     */
    private final ExecutorService metaExecutor = Executors.newFixedThreadPool(
            Math.min(8, Math.max(2, Runtime.getRuntime().availableProcessors())), r -> {
                Thread t = new Thread(r, "album-meta");
                t.setDaemon(true);
                return t;
            });

    private final ConcurrentHashMap<Long, ScanStatus> states = new ConcurrentHashMap<>();
    private final Set<Long> running = ConcurrentHashMap.newKeySet();

    public MediaScanner(MountRepository mountRepository, MediaItemRepository mediaItemRepository,
                        MediaDirStateRepository dirStateRepository, MediaMetadataReader metadataReader,
                        ThumbnailService thumbnailService, WebpanProperties props,
                        PlatformTransactionManager transactionManager, MediaIndexMigration migration) {
        this.mountRepository = mountRepository;
        this.mediaItemRepository = mediaItemRepository;
        this.dirStateRepository = dirStateRepository;
        this.metadataReader = metadataReader;
        this.thumbnailService = thumbnailService;
        this.props = props;
        this.txTemplate = new TransactionTemplate(transactionManager);
        this.migration = migration;
    }

    public record ScanStatus(Long mountId, int total, int processed, int dirsScanned, int dirsSkipped,
                             int added, int updated, int removed, String phase,
                             LocalDateTime startedAt, LocalDateTime finishedAt) {

        public static ScanStatus idle(Long mountId) {
            return new ScanStatus(mountId, 0, 0, 0, 0, 0, 0, 0, "idle", null, null);
        }
    }

    public ScanStatus status(long mountId) {
        return states.getOrDefault(mountId, ScanStatus.idle(mountId));
    }

    public boolean isRunning(long mountId) {
        return running.contains(mountId);
    }

    /** 异步触发增量扫描；已在扫描中则返回 false */
    public boolean scanAsync(long mountId) {
        return scanAsync(mountId, false);
    }

    /**
     * 异步触发扫描。
     *
     * @param full true 时忽略目录指纹，逐个目录重新比对（首轮扫描、手动"全量重扫"）
     */
    public boolean scanAsync(long mountId, boolean full) {
        if (!running.add(mountId)) {
            return false;
        }
        states.put(mountId, new ScanStatus(mountId, 0, 0, 0, 0, 0, 0, 0, "starting", LocalDateTime.now(), null));
        executor.submit(() -> {
            try {
                doScan(mountId, full);
            } catch (Exception e) {
                log.error("扫描相册失败, mountId={}", mountId, e);
                ScanStatus s = status(mountId);
                states.put(mountId, new ScanStatus(mountId, s.total(), s.processed(), s.dirsScanned(),
                        s.dirsSkipped(), s.added(), s.updated(), s.removed(), "failed",
                        s.startedAt(), LocalDateTime.now()));
            } finally {
                running.remove(mountId);
            }
        });
        return true;
    }

    /** 挂载被删除/改路径时清理目录指纹 */
    public void clearDirStates(long mountId) {
        dirStateRepository.deleteByMount(mountId);
    }

    /**
     * 文件监听触发的子树同步：只重新比对给定目录及其子孙。
     * 与定时扫描共用同一个单线程执行器，因此不会与整轮扫描并发改写同一目录，
     * 也不会互相干扰“消失目录”的判定。
     */
    public void syncWatchedDir(long mountId, String relDir) {
        if (relDir == null || relDir.isEmpty()) {
            return;
        }
        executor.submit(() -> {
            try {
                syncSubtree(mountId, relDir);
            } catch (Exception e) {
                log.debug("目录事件同步失败: mount={} dir={} ({})", mountId, relDir, e.toString());
            }
        });
    }

    private void syncSubtree(long mountId, String relDir) throws IOException {
        Mount mount = mountRepository.findById(mountId).orElse(null);
        if (mount == null || !mount.isAlbumEnabled() || !migration.migrateOnce()) {
            return;
        }
        Path root = Path.of(mount.getPhysicalPath()).toAbsolutePath().normalize();
        Path dir = "/".equals(relDir) ? root : root.resolve(relDir.substring(1)).normalize();
        if (!dir.startsWith(root) || !Files.isDirectory(dir)) {
            return;   // 目录自身没了：事件会落在父目录上，由父目录的比对负责清理
        }
        LocalDateTime now = LocalDateTime.now();
        Map<String, DirSnapshot> states = new HashMap<>();
        for (DirSnapshot d : dirStateRepository.findSnapshotsUnder(mountId, relDir, likePrefix(relDir))) {
            states.put(d.relPath(), d);
        }
        Ctx ctx = new Ctx(mountId, mount.getVirtualPath(), true, now, Duration.ofMinutes(2),
                states, props.albumPregenerateLimit(), false);
        scanDir(ctx, dir, relDir, 0);
        cleanupGoneDirs(ctx, mount);
        if (props.albumPregenerateThumbnails() && !ctx.pregen.isEmpty()) {
            pregenerateThumbnails(ctx);
        }
        if (ctx.added + ctx.updated + ctx.removed + ctx.goneDirs > 0) {
            log.info("目录事件同步: {} 新增 {} 变更 {} 清理 {} 消失目录 {}", relDir,
                    ctx.added, ctx.updated, ctx.removed, ctx.goneDirs);
        }
    }

    private void doScan(long mountId, boolean requestedFull) throws IOException {
        Mount mount = mountRepository.findById(mountId).orElse(null);
        if (mount == null) {
            states.put(mountId, new ScanStatus(mountId, 0, 0, 0, 0, 0, 0, 0, "failed",
                    LocalDateTime.now(), LocalDateTime.now()));
            return;
        }
        Path root = Path.of(mount.getPhysicalPath()).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            log.warn("挂载目录不存在, mountId={}, path={}", mountId, root);
            ScanStatus s = status(mountId);
            states.put(mountId, new ScanStatus(mountId, s.total(), s.processed(), s.dirsScanned(),
                    s.dirsSkipped(), s.added(), s.updated(), s.removed(), "failed",
                    s.startedAt(), LocalDateTime.now()));
            return;
        }

        if (!migration.migrateOnce()) {
            ScanStatus s = status(mountId);
            states.put(mountId, new ScanStatus(mountId, s.total(), s.processed(), s.dirsScanned(),
                    s.dirsSkipped(), s.added(), s.updated(), s.removed(), "failed",
                    s.startedAt(), LocalDateTime.now()));
            return;
        }

        LocalDateTime now = LocalDateTime.now();
        boolean full = requestedFull || !props.albumDirFingerprint() || fullSweepDue(mount, now);

        // 目录指纹一次性载入；处理过的目录从 map 中移除，剩下的即为已消失的目录
        Map<String, DirSnapshot> dirStates = new HashMap<>();
        for (DirSnapshot d : dirStateRepository.findSnapshots(mountId)) {
            dirStates.put(d.relPath(), d);
        }

        int quietMinutes = (int) Math.max(2, TimeUnit.MILLISECONDS.toMinutes(Math.max(
                2 * props.albumScanIntervalMs(), Duration.ofMinutes(5).toMillis())));
        Ctx ctx = new Ctx(mountId, mount.getVirtualPath(), full, now,
                Duration.ofMinutes(quietMinutes), dirStates, props.albumPregenerateLimit(), true);

        publish(ctx, mountId, "scanning", false);
        log.info("开始扫描相册: {} ({}) 模式={}", mount.getName(), root, full ? "全量" : "增量");
        scanDir(ctx, root, "/", 0);

        cleanupGoneDirs(ctx, mount);

        mount.setLastScanAt(now);
        if (full) {
            mount.setLastFullSweepAt(now);
        }
        mountRepository.save(mount);

        publish(ctx, mountId, "completed", true);
        log.info("相册扫描完成: {} 目录 {}/跳过 {}, 媒体 {} 个: 新增 {} 变更 {} 清理 {}, 消失目录 {}{}",
                mount.getName(), ctx.dirsScanned, ctx.dirsSkipped, ctx.found,
                ctx.added, ctx.updated, ctx.removed, ctx.goneDirs,
                ctx.errors > 0 ? ", 失败目录 " + ctx.errors : "");

        if (props.albumPregenerateThumbnails() && !ctx.pregen.isEmpty()) {
            pregenerateThumbnails(ctx);
        }
    }

    private boolean fullSweepDue(Mount mount, LocalDateTime now) {
        LocalDateTime last = mount.getLastFullSweepAt();
        return last == null || last.plusMinutes(props.albumFullSweepMinutes()).isBefore(now);
    }

    /**
     * 递归扫描单个目录：先按指纹决定是否列出，再决定是否比对该目录内的文件。
     */
    private void scanDir(Ctx ctx, Path dir, String relDir, int depth) {
        if (depth > MAX_DEPTH) {
            log.warn("目录层级超过 {} 层，跳过: {}", MAX_DEPTH, dir);
            return;
        }
        BasicFileAttributes dirAttrs;
        try {
            dirAttrs = Files.readAttributes(dir, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            // 目录不可访问：已从指纹表移除，不会被误判为消失目录而删除既有条目
            log.debug("无法读取目录属性: {} ({})", dir, e.getMessage());
            return;
        }
        if (!dirAttrs.isDirectory() || dirAttrs.isSymbolicLink()) {
            return;
        }
        ctx.currentDir = relDir;
        LocalDateTime dirModified = millisOf(dirAttrs);
        DirSnapshot snap = ctx.dirStates.remove(relDir);

        // 叶子目录且指纹一致：整目录跳过，一次 IO 与一条 SQL 都不发
        if (snap != null && !ctx.full && snap.childDirCount() == 0
                && snap.dirModified().equals(dirModified) && quietEnough(ctx, dirModified)) {
            ctx.dirsSkipped++;
            return;
        }

        List<FsMedia> media = new ArrayList<>();
        List<Path> subDirs = new ArrayList<>();
        List<String> subRels = new ArrayList<>();
        int entries = 0;
        int childDirs = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                BasicFileAttributes a;
                try {
                    a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                } catch (IOException e) {
                    continue;
                }
                entries++;
                String name = p.getFileName().toString();
                if (a.isDirectory()) {
                    if (!isSkippedDir(name)) {
                        childDirs++;
                        subDirs.add(p);
                        subRels.add(childRel(relDir, name));
                    }
                    continue;
                }
                if (!a.isRegularFile()) {
                    continue;   // 符号链接、设备文件等不进相册
                }
                String kind = MediaTypes.kind(name);
                if (!"image".equals(kind) && !"video".equals(kind)) {
                    continue;
                }
                media.add(new FsMedia(p, name, kind, a.size(), millisOf(a)));
            }
        } catch (IOException e) {
            // 目录无法列出（权限/IO 错误）：保留既有条目，不动指纹
            log.debug("列出目录失败: {} ({})", dir, e.getMessage());
            return;
        }
        ctx.found += media.size();

        // 目录自身 mtime 与条目数均未变化：文件未增删，跳过该目录内的比对（仍需下钻子目录）
        boolean unchanged = snap != null && snap.dirModified().equals(dirModified) && snap.entryCount() == entries;
        if (unchanged && !ctx.full) {
            ctx.dirsSkipped++;
        } else {
            try {
                diffAndWrite(ctx, relDir, media, snap, dirModified, entries, childDirs);
                ctx.dirsScanned++;
            } catch (Exception e) {
                // 单个目录失败不影响其余目录；指纹未更新，下一轮会重试
                ctx.errors++;
                log.warn("比对目录失败: {} ({})", dir, e.toString());
            }
        }

        for (int i = 0; i < subDirs.size(); i++) {
            scanDir(ctx, subDirs.get(i), subRels.get(i), depth + 1);
        }
        if (((ctx.dirsScanned + ctx.dirsSkipped) & 15) == 0) {
            publishProgress(ctx);
        }
    }

    /**
     * 比对该目录内的媒体文件：新增 insert / 变更 update / 缺失 delete，
     * 并与目录指纹在同一事务内提交——中途崩溃不会留下"指纹已更新但条目缺失"的漏洞，
     * 同时一个目录只抢一次 SQLite 写锁（事件风暴时锁竞争的主要来源）。
     * 同一 rel_path 出现多行时保留 id 最大的一行（旧版本未建成唯一索引留下的重复行，自愈）。
     */
    private void diffAndWrite(Ctx ctx, String relDir, List<FsMedia> media, DirSnapshot snap,
                              LocalDateTime dirModified, int entries, int childDirs) {
        long startedAt = System.nanoTime();
        Map<String, MediaIndexRow> existing = new HashMap<>();
        List<Long> dupIds = List.of();
        // 注意：即使目录已无媒体文件也要载入数据库行，否则残留行永远不会被删除
        Map<String, Long> seen = new HashMap<>();
        List<Long> dups = null;
        for (MediaIndexRow row : mediaItemRepository.findInDir(ctx.mountId, relDir)) {
            Long previous = seen.put(row.name(), row.id());
            if (previous != null) {
                if (dups == null) {
                    dups = new ArrayList<>();
                }
                dups.add(Math.min(previous, row.id()));   // 只留最大 id 那行
            }
            if (row.id() != null) {
                existing.put(row.name(), row);
            }
        }
        if (dups != null) {
            dupIds = dups;
            log.warn("发现重复条目 {} 条，清理: mount={} dir={}", dups.size(), ctx.mountId, relDir);
        }

        List<MediaItem> inserts = new ArrayList<>();
        List<Object[]> updates = new ArrayList<>();   // [id, MediaItem] 成对，避免 merge
        List<Long> gone = new ArrayList<>();
        final List<Long> duplicates = dupIds;          // lambda 只能捕获最终变量

        // 第一遍：区分未变更（直接计数）与需要读元数据的变更文件
        List<FsMedia> changedFiles = new ArrayList<>();
        List<MediaIndexRow> changedOld = new ArrayList<>();   // 与 changedFiles 一一对应，null 表示新增
        for (FsMedia f : media) {
            MediaIndexRow old = existing.remove(f.name());
            boolean changed = old == null
                    || old.fileSize() != f.size()
                    || !Objects.equals(old.fileModified(), f.modified())
                    || old.takenAt() == null
                    || outdatedReader(old)
                    || upgradeFromFileName(old, f);
            if (old != null && !changed) {
                ctx.processed++;
                continue;   // 未变更：什么都不做
            }
            changedFiles.add(f);
            changedOld.add(old);
        }

        // 第二遍：分批并行解析元数据（首轮上万张照片的瓶颈就在这里），
        // 每批完成即更新计数并发布进度，大目录内部也能看到前进
        final int metaBatch = 64;
        for (int start = 0; start < changedFiles.size(); start += metaBatch) {
            int end = Math.min(start + metaBatch, changedFiles.size());
            List<Future<MediaMetadataReader.Meta>> pending = new ArrayList<>(end - start);
            for (FsMedia f : changedFiles.subList(start, end)) {
                pending.add(metaExecutor.submit(() -> readMeta(ctx, f)));
            }
            for (int i = start; i < end; i++) {
                FsMedia f = changedFiles.get(i);
                MediaIndexRow old = changedOld.get(i);
                MediaMetadataReader.Meta meta = awaitMeta(pending.get(i - start), f);
                MediaItem item = toItem(ctx.mountId, relDir, f, meta);
                if (old == null) {
                    inserts.add(item);
                    ctx.added++;
                } else {
                    updates.add(new Object[]{old.id(), item});
                    ctx.updated++;
                }
                ctx.processed++;
                ctx.enqueue(f, meta, relDir);
            }
            if (ctx.reportProgress) {
                publishProgress(ctx);
            }
        }
        for (MediaIndexRow row : existing.values()) {
            if (row.id() != null) {
                gone.add(row.id());
            }
        }
        ctx.removed += gone.size();

        txTemplate.executeWithoutResult(status -> {
            if (!duplicates.isEmpty()) {
                for (int i = 0; i < duplicates.size(); i += CHUNK) {
                    mediaItemRepository.deleteByIds(duplicates.subList(i, Math.min(i + CHUNK, duplicates.size())));
                }
            }
            for (int i = 0; i < gone.size(); i += CHUNK) {
                mediaItemRepository.deleteByIds(gone.subList(i, Math.min(i + CHUNK, gone.size())));
            }
            for (Object[] u : updates) {
                MediaItem it = (MediaItem) u[1];
                mediaItemRepository.updateIndex((Long) u[0], it.getName(), it.getKind(), it.getMimeType(),
                        it.getParentPath(), it.getFileSize(), it.getFileModified(), it.getTakenAt(),
                        it.getTakenSource(), it.getWidth(), it.getHeight(), it.getDurationMs(),
                        it.getOrientation(), it.getMetaVersion());
            }
            if (!inserts.isEmpty()) {
                mediaItemRepository.saveAll(inserts);
            }
            // 目录指纹与媒体行同事务：一个目录只提交一次，减少写锁竞争窗口
            LocalDateTime checkedAt = ctx.now;
            if (snap == null) {
                MediaDirState state = new MediaDirState();
                state.setMountId(ctx.mountId);
                state.setRelPath(relDir);
                state.setDirModified(dirModified);
                state.setEntryCount(entries);
                state.setChildDirCount(childDirs);
                state.setCheckedAt(checkedAt);
                dirStateRepository.save(state);
            } else {
                dirStateRepository.touch(snap.id(), dirModified, entries, childDirs, checkedAt);
            }
        });

        // 目录级耗时：打开 info 日志时可直接定位哪个目录拖慢了扫描
        if (log.isDebugEnabled() && (!inserts.isEmpty() || !updates.isEmpty() || !gone.isEmpty())) {
            log.info("目录比对: {} 新增 {} 变更 {} 清理 {}（{}ms）", relDir,
                    inserts.size(), updates.size(), gone.size(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt));
        }
    }

    /**
     * 旧版本以 mtime 兜底的行，如果文件名里能解析出日期则重算一次，
     * 让新增的“文件名日期”规则对存量条目自动生效；升级后 source 不再是 mtime，不会反复触发。
     * 解析是纯字符串操作，命中才会重读元数据。
     */
    private static boolean upgradeFromFileName(MediaIndexRow old, FsMedia f) {
        return "mtime".equals(old.takenSource())
                && MediaMetadataReader.parseFileNameDate(f.name()) != null;
    }

    /**
     * 解析规则版本落后于当前实现：重读一次，让新加的 IFD0 日期、mp4 容器时间、ffprobe 兜底
     * 等规则对存量条目生效。写回时会带上新版本号，因此每个文件只重读一次。
     */
    private static boolean outdatedReader(MediaIndexRow old) {
        Integer version = old.metaVersion();
        return version == null || version < MediaMetadataReader.READER_VERSION;
    }

    /** 指纹表中剩余的目录 = 本轮没有访问到 = 已被删除（或改名为隐藏目录） */
    private void cleanupGoneDirs(Ctx ctx, Mount mount) {
        if (ctx.dirStates.isEmpty()) {
            return;
        }
        List<DirSnapshot> gone = new ArrayList<>(ctx.dirStates.values());
        txTemplate.executeWithoutResult(status -> {
            List<Long> ids = new ArrayList<>(gone.size());
            for (DirSnapshot d : gone) {
                mediaItemRepository.deleteUnderDir(ctx.mountId, d.relPath(), likePrefix(d.relPath()));
                ids.add(d.id());
            }
            for (int i = 0; i < ids.size(); i += CHUNK) {
                dirStateRepository.deleteByIds(ids.subList(i, Math.min(i + CHUNK, ids.size())));
            }
        });
        ctx.goneDirs = gone.size();
        log.info("清理已消失的目录: {} 个 (挂载 {})", gone.size(), mount.getName());
    }

    private MediaMetadataReader.Meta readMeta(Ctx ctx, FsMedia f) {
        try {
            return metadataReader.read(f.path(), f.kind(), f.modified());
        } catch (Exception e) {
            log.debug("读取媒体元数据失败: {} ({})", f.path(), e.getMessage());
            return new MediaMetadataReader.Meta(f.modified(), "mtime", null, null, null, null, null);
        }
    }

    /** 取并行元数据读取结果；线程中断时恢复标志并回退到 mtime，不中断整轮扫描 */
    private static MediaMetadataReader.Meta awaitMeta(Future<MediaMetadataReader.Meta> future, FsMedia f) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new MediaMetadataReader.Meta(f.modified(), "mtime", null, null, null, null, null);
        } catch (ExecutionException e) {
            return new MediaMetadataReader.Meta(f.modified(), "mtime", null, null, null, null, null);
        }
    }

    private MediaItem toItem(long mountId, String relDir, FsMedia f, MediaMetadataReader.Meta meta) {
        MediaItem item = new MediaItem();
        item.setMountId(mountId);
        item.setRelPath(childRel(relDir, f.name()));
        item.setParentPath(relDir);
        item.setName(f.name());
        // 真实格式优先于扩展名：/api/fs/view 靠 mime_type 判断要不要转码，写错了就又是空白一张
        String mime = meta.mime() != null ? meta.mime() : MediaTypes.mime(f.name());
        String realKind = MediaTypes.kindOfMime(mime);
        item.setKind(realKind != null ? realKind : f.kind());
        item.setMimeType(mime);
        item.setFileSize(f.size());
        item.setFileModified(f.modified());
        LocalDateTime takenAt = meta.takenAt() == null ? f.modified() : meta.takenAt();
        item.setTakenAt(takenAt.truncatedTo(ChronoUnit.MILLIS));
        item.setTakenSource(meta.source());
        item.setWidth(meta.width());
        item.setHeight(meta.height());
        item.setDurationMs(meta.durationMs());
        item.setOrientation(meta.orientation());
        item.setMetaVersion(MediaMetadataReader.READER_VERSION);
        return item;
    }

    private void pregenerateThumbnails(Ctx ctx) {
        List<PregenTask> tasks = new ArrayList<>(ctx.pregen);
        tasks.sort(Comparator.comparing(PregenTask::mtime).reversed());   // 新的（时间线首屏）优先
        log.info("预生成缩略图: {} 项（队列上限 {}）", tasks.size(), props.albumPregenerateLimit());
        for (PregenTask t : tasks) {
            thumbnailExecutor.submit(() -> {
                try {
                    thumbnailService.thumbnail(t.virtualPath(), 400);
                } catch (Exception ignored) {
                    // 某些文件无法生成缩略图（格式不支持等），跳过；按需请求时会再试
                }
            });
        }
    }

    private void publish(Ctx ctx, long mountId, String phase, boolean finished) {
        states.put(mountId, new ScanStatus(mountId, ctx.found, ctx.processed, ctx.dirsScanned,
                ctx.dirsSkipped, ctx.added, ctx.updated, ctx.removed, phase,
                ctx.now, finished ? LocalDateTime.now() : null));
    }

    /**
     * 发布扫描进度供前端轮询，同时按间隔打印进度日志：
     * 首轮上万张照片时能在控制台持续看到处理量与当前目录，便于定位卡顿。
     */
    private void publishProgress(Ctx ctx) {
        if (!ctx.reportProgress) {
            return;
        }
        publish(ctx, ctx.mountId, "scanning", false);
        long now = System.currentTimeMillis();
        if (now - ctx.lastLogAt < PROGRESS_LOG_INTERVAL_MS) {
            return;
        }
        ctx.lastLogAt = now;
        log.info("扫描进度: mount={} 已处理 {}/{} 个文件，目录 {}+{}（扫描/跳过），新增 {} 变更 {} 清理 {}，当前目录 {}",
                ctx.mountId, ctx.processed, ctx.found, ctx.dirsScanned, ctx.dirsSkipped,
                ctx.added, ctx.updated, ctx.removed, ctx.currentDir);
    }

    /**
     * mtime 粒度保护：文件系统的时间戳精度可能粗至 1-2 秒（exFAT/FAT、部分网络共享），
     * 刚被改动过的目录不信任指纹，避免"同一秒内新增文件"被永久漏掉。
     */
    private boolean quietEnough(Ctx ctx, LocalDateTime dirModified) {
        return dirModified.isBefore(ctx.now.minus(ctx.quietWindow));
    }

    /** 统一截断到毫秒：SQLite 侧 LocalDateTime 以 epoch 毫秒存储，保留纳秒会导致永远判定为"已变更" */
    private static LocalDateTime millisOf(BasicFileAttributes attrs) {
        return LocalDateTime.ofInstant(attrs.lastModifiedTime().toInstant(), ZoneId.systemDefault())
                .truncatedTo(ChronoUnit.MILLIS);
    }

    static String childRel(String relDir, String name) {
        return "/".equals(relDir) ? "/" + name : relDir + "/" + name;
    }

    /** LIKE 前缀：转义 ! % _ （文件名中合法），使 /a/b 只匹配 /a/b/ 之下的路径 */
    static String likePrefix(String relDir) {
        StringBuilder sb = new StringBuilder(relDir.length() + 4);
        for (int i = 0; i < relDir.length(); i++) {
            char c = relDir.charAt(i);
            if (c == '!' || c == '%' || c == '_') {
                sb.append('!');
            }
            sb.append(c);
        }
        // 根目录已经是 "/"，不能再补一层斜杠，否则 "//%" 匹配不到 "/xxx"，
        // 会导致同步根目录时把已存在的子目录指纹当成新行插入而顶碎唯一索引
        return sb.append(relDir.endsWith("/") ? "%" : "/%").toString();
    }

    static boolean isSkippedDir(String name) {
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
        metaExecutor.shutdownNow();
    }

    /** 单个媒体文件的磁盘快照 */
    private record FsMedia(Path path, String name, String kind, long size, LocalDateTime modified) {
    }

    /** 待预生成缩略图的条目（虚拟路径 + 排序用的拍摄时间） */
    private record PregenTask(String virtualPath, LocalDateTime mtime) {
    }

    /** 一轮扫描的上下文与计数器 */
    private static final class Ctx {
        final long mountId;
        final String virtualRoot;
        final boolean full;
        final LocalDateTime now;
        final Duration quietWindow;
        final Map<String, DirSnapshot> dirStates;
        final int pregenLimit;
        /** 整轮扫描（doScan）才对外发布进度；watcher 触发的子树同步是静默的 */
        final boolean reportProgress;
        /** 按拍摄时间保留最新 pregenLimit 项，避免首轮导入时无界排队 */
        final PriorityQueue<PregenTask> pregen;

        /** 当前正在处理的目录，仅用于进度日志 */
        String currentDir = "";
        /** 上次打印进度日志的时间戳（毫秒），节流用 */
        long lastLogAt;

        int found;
        int processed;
        int dirsScanned;
        int dirsSkipped;
        int added;
        int updated;
        int removed;
        int goneDirs;
        int errors;

        Ctx(long mountId, String virtualRoot, boolean full, LocalDateTime now, Duration quietWindow,
            Map<String, DirSnapshot> dirStates, int pregenLimit, boolean reportProgress) {
            this.mountId = mountId;
            this.virtualRoot = virtualRoot;
            this.full = full;
            this.now = now;
            this.quietWindow = quietWindow;
            this.dirStates = dirStates;
            this.pregenLimit = pregenLimit;
            this.reportProgress = reportProgress;
            this.pregen = new PriorityQueue<>(Comparator.comparing(PregenTask::mtime));
        }

        void enqueue(FsMedia f, MediaMetadataReader.Meta meta, String relDir) {
            if (pregenLimit <= 0) {
                return;
            }
            LocalDateTime mtime = meta.takenAt() != null ? meta.takenAt() : f.modified();
            pregen.offer(new PregenTask(virtualRoot + childRel(relDir, f.name()), mtime));
            while (pregen.size() > pregenLimit) {
                pregen.poll();   // 丢弃最旧的，保留时间线首屏附近的新内容
            }
        }
    }
}
