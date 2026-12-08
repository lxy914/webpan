package com.liuxy.webpan.album;

import com.liuxy.webpan.config.WebpanProperties;
import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.mount.MountRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 监听相册挂载的目录树，让外部拷入/删除/改名的照片不必等下一轮定时扫描。
 * <p>
 * 定位是<b>降低延迟</b>而非保证正确：任何漏掉的事件（溢出、网络盘不投递事件、超出目录预算）
 * 都由定时扫描纠正，因此在不支持变更通知的文件系统上会安静退化，不会有数据风险。
 * <p>
 * 事件按目录归并：往一个目录里拷 1000 张图只会触发该目录的一次重新比对；
 * 攒到 1 秒静默（或最多 15 秒）后批量提交给扫描线程，与定时扫描共用同一单线程执行器，
 * 天然串行，不会与整轮扫描并发改写同一目录。
 * <p>
 * 附带效果：本地磁盘上的就地覆盖会触发 ENTRY_MODIFY，从而被及时重新比对——
 * 这类变更此前只能等周期性全量核对。
 */
@Component
public class AlbumWatcher {

    private static final Logger log = LoggerFactory.getLogger(AlbumWatcher.class);

    /** 静默该时长后提交攒下的目录 */
    private static final long SETTLE_MS = 1000;
    /** 事件持续不断时也定期提交 */
    private static final long MAX_HOLD_MS = 15_000;
    /** 攒够多少个目录就提交 */
    private static final int FLUSH_BATCH = 64;
    private static final int MAX_DEPTH = 64;

    private final MediaScanner scanner;
    private final MountRepository mountRepository;
    private final WebpanProperties props;

    private final Set<Long> wanted = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<Long> pendingMounts = new ConcurrentLinkedQueue<>();
    private final Set<Long> queuedMounts = ConcurrentHashMap.newKeySet();
    /** 以下三个仅在监听线程内访问 */
    private final Map<WatchKey, Watched> keys = new HashMap<>();
    private final Map<Long, Path> roots = new HashMap<>();
    private final Map<Long, Integer> budget = new HashMap<>();
    private final Set<Long> budgetWarned = new java.util.HashSet<>();
    private final LinkedHashSet<Watched> dirty = new LinkedHashSet<>();
    /** 事件中出现的新技术，推迟到下一轮循环再注册，避免阻塞事件读取 */
    private final Set<Watched> newDirs = new LinkedHashSet<>();

    private final AtomicBoolean stopped = new AtomicBoolean();
    private volatile WatchService service;
    private volatile long firstDirtyAt;
    private Thread thread;

    public AlbumWatcher(MediaScanner scanner, MountRepository mountRepository, WebpanProperties props) {
        this.scanner = scanner;
        this.mountRepository = mountRepository;
        this.props = props;
    }

    record Watched(long mountId, String relDir) {
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!props.albumWatch()) {
            log.info("目录监听已关闭 (webpan.album-watch=false)，外部变更依赖定时扫描");
            return;
        }
        try {
            service = java.nio.file.FileSystems.getDefault().newWatchService();
        } catch (IOException | UnsupportedOperationException | Error e) {
            log.warn("无法初始化目录监听（当前文件系统不支持）: {}", e.toString());
            return;
        }
        for (Mount mount : mountRepository.findAll()) {
            if (mount.isAlbumEnabled()) {
                watch(mount.getId());
            }
        }
        thread = new Thread(this::loop, "album-watcher");
        thread.setDaemon(true);
        thread.start();
    }

    /** 新增挂载或路径变化后调用；监听未启动时为空操作（定时扫描兜底） */
    public void watch(long mountId) {
        if (service == null || stopped.get()) {
            return;
        }
        if (wanted.add(mountId) && queuedMounts.add(mountId)) {
            pendingMounts.add(mountId);
        }
    }

    /** 删除挂载：停止监听并释放其目录 key */
    public void unwatch(long mountId) {
        wanted.remove(mountId);
        queuedMounts.remove(mountId);
        pendingMounts.remove(mountId);
    }

    /** 挂载路径变化：先释放旧的再重新注册 */
    public void rewatch(long mountId) {
        unwatch(mountId);
        watch(mountId);
    }

    private void loop() {
        WatchService ws = service;
        while (!stopped.get()) {
            try {
                drainMounts(ws);
                WatchKey key = ws.poll(SETTLE_MS, TimeUnit.MILLISECONDS);
                if (key == null) {
                    flushIfDue(false);
                    continue;
                }
                collect(key);
                flushIfDue(true);
            } catch (ClosedWatchServiceException e) {
                return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                log.debug("目录监听异常: {}", e.toString());
                sleep();
            }
        }
    }

    private void drainMounts(WatchService ws) {
        Long mountId;
        boolean pruned = false;
        while ((mountId = pendingMounts.poll()) != null) {            queuedMounts.remove(mountId);
            Mount mount = wanted.contains(mountId) ? mountRepository.findById(mountId).orElse(null) : null;
            if (mount == null || !mount.isAlbumEnabled()) {
                wanted.remove(mountId);
                roots.remove(mountId);
                continue;
            }
            Path root;
            try {
                root = Path.of(mount.getPhysicalPath()).toAbsolutePath().normalize();
            } catch (RuntimeException e) {
                continue;
            }
            if (!Files.isDirectory(root)) {
                log.debug("挂载目录暂不可用，跳过监听: {}", root);
                continue;
            }
            roots.put(mountId, root);
            budget.put(mountId, props.albumWatchMaxDirs());
            int count = registerTree(ws, mountId, root, "/", 0);
            log.info("目录监听: {} 注册 {} 个目录（上限 {}）", mount.getName(), count, props.albumWatchMaxDirs());
            pruned = true;
        }
        if (pruned || dirty.isEmpty()) {
            keys.entrySet().removeIf(e -> !wanted.contains(e.getValue().mountId()));
        }
        // 上一轮事件里发现的新目录：现在才注册，事件读取已经排空
        if (!newDirs.isEmpty()) {
            Set<Watched> fresh = new LinkedHashSet<>(newDirs);
            newDirs.clear();
            for (Watched w : fresh) {
                Path root = roots.get(w.mountId());
                if (root == null || !wanted.contains(w.mountId())) {
                    continue;
                }
                Path dir = "/".equals(w.relDir()) ? root : root.resolve(w.relDir().substring(1));
                if (Files.isDirectory(dir)) {
                    registerTree(ws, w.mountId(), dir, w.relDir(), 0);
                }
            }
        }
    }

    /** 递归注册目录，返回注册数量；受每挂载目录预算限制 */
    private int registerTree(WatchService ws, long mountId, Path dir, String relDir, int depth) {
        Integer left = budget.get(mountId);
        if (left == null || left <= 0) {
            if (left != null && left == 0 && budgetWarned.add(mountId)) {
                log.warn("目录监听数量达到上限 {}，其余目录依赖定时扫描发现变更（mountId={}）",
                        props.albumWatchMaxDirs(), mountId);
            }
            return 0;
        }
        if (depth > MAX_DEPTH) {
            return 0;
        }
        if (!register(ws, mountId, dir, relDir)) {
            return 0;
        }
        budget.put(mountId, left - 1);
        int count = 1;
        List<Path> subDirs = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                try {
                    if (Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                            && !MediaScanner.isSkippedDir(p.getFileName().toString())) {
                        subDirs.add(p);
                    }
                } catch (SecurityException e) {
                    // 无权访问，跳过
                }
            }
        } catch (IOException e) {
            return count;
        }
        for (Path sub : subDirs) {
            count += registerTree(ws, mountId, sub,
                    MediaScanner.childRel(relDir, sub.getFileName().toString()), depth + 1);
        }
        return count;
    }

    private boolean register(WatchService ws, long mountId, Path dir, String relDir) {
        try {
            WatchKey key = dir.register(ws,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_DELETE,
                    StandardWatchEventKinds.ENTRY_MODIFY);
            keys.put(key, new Watched(mountId, relDir));
            return true;
        } catch (IOException | RuntimeException e) {
            return false;   // 目录可能已被删除或不可达
        }
    }

    private void collect(WatchKey key) {
        Watched w = keys.get(key);
        if (w == null) {
            key.reset();
            return;
        }
        boolean changed = false;
        for (WatchEvent<?> event : key.pollEvents()) {
            if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                // 事件队列溢出：整目录重新比对即可补齐
                changed = true;
                continue;
            }
            Path name = (Path) event.context();
            if (name == null) {
                continue;
            }
            changed = true;
            String childRel = MediaScanner.childRel(w.relDir(), name.toString());
            Path root = roots.get(w.mountId());
            if (root == null || event.kind() != StandardWatchEventKinds.ENTRY_CREATE) {
                continue;
            }
            Path child = "/".equals(childRel) ? root : root.resolve(childRel.substring(1));
            if (Files.isDirectory(child, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                newDirs.add(new Watched(w.mountId(), childRel));   // 稍后注册，本轮先交给父目录比对
            }
        }
        if (changed) {
            markDirty(w.mountId(), w.relDir());
        }
        if (!key.reset()) {
            // 该目录已不可访问：交给父目录的比对清理
            keys.remove(key);
            markDirty(w.mountId(), parentRel(w.relDir()));
        }
    }

    private void markDirty(long mountId, String relDir) {
        if (!wanted.contains(mountId)) {
            return;
        }
        if (dirty.add(new Watched(mountId, relDir)) && firstDirtyAt == 0) {
            firstDirtyAt = System.currentTimeMillis();
        }
    }

    private void flushIfDue(boolean busy) {
        if (dirty.isEmpty()) {
            firstDirtyAt = 0;
            return;
        }
        long held = System.currentTimeMillis() - firstDirtyAt;
        if (!busy || dirty.size() >= FLUSH_BATCH || held >= MAX_HOLD_MS) {
            flush();
        }
    }

    private void flush() {
        List<Watched> batch = new ArrayList<>(dirty);
        dirty.clear();
        firstDirtyAt = 0;
        for (Watched w : mergeAncestors(batch)) {
            try {
                scanner.syncWatchedDir(w.mountId(), w.relDir());
            } catch (RuntimeException e) {
                log.debug("提交目录同步失败: {}", w);
            }
        }
    }

    /**
     * 同一挂载下互为祖先/后代的目录只保留最上层：syncWatchedDir 本身会递归比对整棵子树，
     * 逐个提交子目录会让同一次变更被重复写库 N 次（批量拷入整棵相册树时可达数百个），
     * 这是 SQLite 写锁竞争的主要来源。
     */
    static List<Watched> mergeAncestors(List<Watched> dirs) {
        Map<Long, List<String>> byMount = new LinkedHashMap<>();
        for (Watched w : dirs) {
            byMount.computeIfAbsent(w.mountId(), k -> new ArrayList<>()).add(w.relDir());
        }
        List<Watched> merged = new ArrayList<>(byMount.size());
        for (Map.Entry<Long, List<String>> e : byMount.entrySet()) {
            List<String> paths = e.getValue();
            paths.sort(Comparator.comparingInt(String::length));
            List<String> kept = new ArrayList<>(paths.size());
            for (String path : paths) {
                boolean covered = false;
                for (String ancestor : kept) {
                    if (isAncestor(ancestor, path)) {
                        covered = true;
                        break;
                    }
                }
                if (!covered) {
                    kept.add(path);
                }
            }
            for (String path : kept) {
                merged.add(new Watched(e.getKey(), path));
            }
        }
        return merged;
    }

    private static boolean isAncestor(String ancestor, String path) {
        return "/".equals(ancestor) || path.equals(ancestor) || path.startsWith(ancestor + "/");
    }

    private static String parentRel(String relDir) {
        int i = relDir.lastIndexOf('/');
        return i <= 0 ? "/" : relDir.substring(0, i);
    }

    private void sleep() {
        try {
            Thread.sleep(SETTLE_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @PreDestroy
    public void stop() {
        stopped.set(true);
        if (thread != null) {
            thread.interrupt();
        }
        WatchService ws = service;
        service = null;
        if (ws != null) {
            try {
                ws.close();
            } catch (IOException ignored) {
                // 退出时忽略
            }
        }
    }
}
