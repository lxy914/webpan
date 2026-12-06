package com.liuxy.webpan.media;

import com.liuxy.webpan.config.WebpanProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 缩略图缓存治理。
 * <p>
 * 缓存布局是 {@code <数据目录>/thumbnails/<哈希前2位>/<哈希>.jpg}，只增不减：文件被替换、
 * 请求过新宽度、反复失败的条目都会留下副本；生成中断还会留下临时文件。这里每天回收一次，
 * 上限由 {@code webpan.thumbnail-cache-max-mb} 控制（0 表示不限制容量，但仍会清过期标记与临时文件）。
 * <p>
 * 淘汰按<b>目录桶</b>整批回收：哈希前缀把文件近似均匀地打散到最多 256 个桶，桶内最新 mtime
 * 近似代表这批缩略图最后一次被生成的时间（相册按时间倒序浏览，老照片的桶自然最旧）。
 * 从最旧的桶开始删，直到回落到上限的 90%。好处是内存占用为 O(桶数) 而非 O(文件数)——
 * 不会为了清缓存先把几十万条路径读进堆里再排序；代价是可能多删一点，被删的会在访问时重新生成。
 */
@Component
public class ThumbnailCacheSweeper {

    private static final Logger log = LoggerFactory.getLogger(ThumbnailCacheSweeper.class);

    /** 回落到上限的这个比例，避免每天卡在临界值上来回抖动 */
    private static final double TARGET_RATIO = 0.9;
    /** 失败标记超过该天数即过期（文件若已变化，哈希不同，标记本也就失效了） */
    private static final long MARKER_TTL_DAYS = 30;
    /** 生成中途残留的临时文件超过该时长即可回收 */
    private static final long TEMP_TTL_MINUTES = 60;
    /** 刚生成的可能正被请求线程持有，不动 */
    private static final long GRACE_MINUTES = 10;

    private final WebpanProperties props;
    private final AtomicBoolean running = new AtomicBoolean();

    public ThumbnailCacheSweeper(WebpanProperties props) {
        this.props = props;
    }

    /** 清理结果，便于测试与日志 */
    public record Result(int buckets, int files, long bytes, int markers, int temp) {
        public boolean didAnything() {
            return buckets > 0 || markers > 0 || temp > 0;
        }
    }

    /** 一个哈希前缀目录的统计 */
    private record Bucket(Path dir, long size, long newest, int markers) {
    }

    @Scheduled(fixedDelay = 24 * 60 * 60_000L, initialDelay = 300_000L)
    public void scheduledSweep() {
        try {
            sweep();
        } catch (Exception e) {
            log.warn("缩略图缓存清理失败: {}", e.toString());
        }
    }

    public Result sweep() throws IOException {
        Path cache = props.thumbnailsPath();
        if (!Files.isDirectory(cache) || !running.compareAndSet(false, true)) {
            return new Result(0, 0, 0, 0, 0);
        }
        try {
            return doSweep(cache);
        } finally {
            running.set(false);
        }
    }

    private Result doSweep(Path cache) throws IOException {
        long now = System.currentTimeMillis();
        List<Bucket> buckets = new ArrayList<>();
        long total = 0;
        int markers = 0;
        int temp = 0;

        try (DirectoryStream<Path> top = Files.newDirectoryStream(cache)) {
            for (Path entry : top) {
                if (Files.isDirectory(entry)) {
                    Bucket b = scanBucket(entry, now);
                    total += b.size();
                    markers += b.markers();
                    buckets.add(b);
                } else if (entry.getFileName().toString().startsWith("thumb-")
                        && age(entry, now) > TimeUnit.MINUTES.toMillis(TEMP_TTL_MINUTES)
                        && delete(entry)) {
                    temp++;
                }
            }
        }

        int bucketsDeleted = 0;
        int files = 0;
        long freed = 0;
        long capBytes = props.thumbnailCacheMaxMb() * 1024L * 1024L;
        if (props.thumbnailCacheMaxMb() > 0 && total > capBytes) {
            long target = (long) (capBytes * TARGET_RATIO);
            buckets.sort(Comparator.comparingLong(Bucket::newest));
            for (Bucket b : buckets) {
                if (total <= target) {
                    break;
                }
                long[] r = drainBucket(b.dir(), now);
                total -= r[0];
                files += (int) r[1];
                bucketsDeleted++;
                freed += r[0];
            }
        }

        Result result = new Result(bucketsDeleted, files, freed, markers, temp);
        if (result.didAnything()) {
            log.info("缩略图缓存清理: 淘汰 {} 个目录桶 / {} 个文件 ({} MB), 过期标记 {} 个, 临时文件 {} 个, 剩余约 {} MB",
                    bucketsDeleted, files, freed / 1048576, markers, temp, total / 1048576);
        }
        return result;
    }

    /** 统计单个桶：jpg 总量与最新 mtime，顺带删除过期失败标记 */
    private Bucket scanBucket(Path dir, long now) {
        long size = 0;
        long newest = Long.MIN_VALUE;
        int markers = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                String name = p.getFileName().toString();
                if (name.endsWith(".fail")) {
                    if (age(p, now) > TimeUnit.DAYS.toMillis(MARKER_TTL_DAYS) && delete(p)) {
                        markers++;
                    }
                    continue;
                }
                size += size(p);
                newest = Math.max(newest, lastModified(p, now));
            }
        } catch (IOException e) {
            log.debug("统计缩略图目录失败: {}", dir);
        }
        return new Bucket(dir, size, newest, markers);
    }

    /** 删除桶内过了宽限期的文件并移除空目录，返回 [释放字节数, 删除个数] */
    private long[] drainBucket(Path dir, long now) {
        long freed = 0;
        long count = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                if (lastModified(p, now) > now - TimeUnit.MINUTES.toMillis(GRACE_MINUTES)) {
                    continue;
                }
                long s = size(p);
                if (delete(p)) {
                    freed += s;
                    count++;
                }
            }
        } catch (IOException e) {
            log.debug("清理缩略图目录失败: {}", dir);
        }
        try {
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
            // 目录里还有正在使用的文件，保留到下轮
        }
        return new long[]{freed, count};
    }

    private long age(Path p, long now) {
        return now - lastModified(p, now);
    }

    private long lastModified(Path p, long fallback) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return fallback;
        }
    }

    private long size(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return 0;
        }
    }

    private boolean delete(Path p) {
        try {
            return Files.deleteIfExists(p);   // 正被请求线程占用时失败，留给下一轮
        } catch (IOException e) {
            return false;
        }
    }
}
