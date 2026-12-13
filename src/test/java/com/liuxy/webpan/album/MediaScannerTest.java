package com.liuxy.webpan.album;

import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.mount.MountRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 目录指纹增量扫描的行为测试：未变更的目录不产生任何写入，新增/删除只影响所在目录，
 * 整个目录消失时清理其条目与指纹。
 */
@SpringBootTest(properties = {
        "webpan.data-dir=./target/test-data",
        "webpan.album-auto-scan=false",
        "webpan.album-periodic-scan=false",
        "webpan.album-watch=false",
        "webpan.album-pregenerate-thumbnails=false"
})
class MediaScannerTest {

    static {
        // 单独运行本类时也要能建库：@SpringBootTest 不执行 main 中的 initializer
        try {
            Files.createDirectories(Path.of("./target/test-data").toAbsolutePath().normalize());
        } catch (IOException e) {
            throw new UncheckedIOException("无法创建测试数据目录", e);
        }
    }

    @TempDir
    Path root;

    @Autowired
    MediaScanner scanner;
    @Autowired
    MediaItemRepository mediaItemRepository;
    @Autowired
    MediaDirStateRepository dirStateRepository;
    @Autowired
    MountRepository mountRepository;
    @Autowired
    MediaIndexMigration migration;
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    Long mountId;

    @BeforeEach
    void createMount() {
        Mount mount = new Mount();
        mount.setName("test-" + System.nanoTime());
        mount.setPhysicalPath(root.toString());
        mount.setVirtualPath("/itest-" + System.nanoTime());
        mount.setAlbumEnabled(true);
        mountRepository.save(mount);
        mountId = mount.getId();
    }

    @AfterEach
    void removeMount() {
        mediaItemRepository.deleteByMount(mountId);
        dirStateRepository.deleteByMount(mountId);
        mountRepository.deleteById(mountId);
    }

    @Test
    void incrementalScanKeepsUnchangedDirectoriesIntact() throws Exception {
        write("2024/a.jpg");
        write("2024/b.jpg");
        write("2023/c.jpg");

        scan();
        assertThat(relPaths()).containsExactlyInAnyOrder("/2024/a.jpg", "/2024/b.jpg", "/2023/c.jpg");
        assertThat(dirStateRepository.findSnapshots(mountId).stream().map(DirSnapshot::relPath))
                .containsExactlyInAnyOrder("/", "/2024", "/2023");
        MediaScanner.ScanStatus first = scanner.status(mountId);
        assertThat(first.added()).isEqualTo(3);

        // 什么都没改：不应产生任何写入，且未变更目录被跳过
        scan();
        MediaScanner.ScanStatus second = scanner.status(mountId);
        assertThat(second.added()).isZero();
        assertThat(second.updated()).isZero();
        assertThat(second.removed()).isZero();
        assertThat(second.dirsSkipped()).isGreaterThanOrEqualTo(2);
        assertThat(relPaths()).hasSize(3);

        // 新增一个文件 + 删除另一个文件：只有涉及到的目录发生变化
        write("2024/d.jpg");
        Files.delete(Path.of(root.toString(), "2023", "c.jpg"));
        scan();
        assertThat(relPaths()).containsExactlyInAnyOrder("/2024/a.jpg", "/2024/b.jpg", "/2024/d.jpg");
        MediaScanner.ScanStatus third = scanner.status(mountId);
        assertThat(third.added()).isEqualTo(1);
        assertThat(third.removed()).isEqualTo(1);
        assertThat(third.updated()).isZero();

        // 新建子目录并放入文件
        write("2024/new/e.jpg");
        scan();
        assertThat(relPaths()).hasSize(4);
        assertThat(scanner.status(mountId).added()).isEqualTo(1);

        // 整个目录被删除：清理其媒体条目与目录指纹
        Files.delete(Path.of(root.toString(), "2024", "new", "e.jpg"));
        Files.delete(Path.of(root.toString(), "2024", "new"));
        Files.delete(Path.of(root.toString(), "2023"));
        scan();
        assertThat(relPaths()).containsExactlyInAnyOrder("/2024/a.jpg", "/2024/b.jpg", "/2024/d.jpg");
        assertThat(dirStateRepository.findSnapshots(mountId).stream().map(DirSnapshot::relPath))
                .containsExactlyInAnyOrder("/", "/2024");
    }

    /**
     * 文档化的取舍：就地覆盖同名文件只改文件自身的 mtime，不会上冒到目录 mtime，
     * 因此增量（指纹）扫描发现不了，需要全量核对或手动“全量重扫”。
     */
    @Test
    void inPlaceEditNeedsFullSweep() throws Exception {
        Path file = write("2025/x.jpg");

        scan();
        assertThat(mediaItemRepository.findInDir(mountId, "/2025")).hasSize(1);
        assertThat(mediaItemRepository.findInDir(mountId, "/2025").get(0).fileSize()).isEqualTo(6);

        Files.write(file, new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9});
        assertThat(Files.size(file)).isEqualTo(9);

        scan();
        assertThat(scanner.status(mountId).updated()).as("增量扫描按目录指纹跳过，不会发现就地覆盖").isZero();
        assertThat(mediaItemRepository.findInDir(mountId, "/2025").get(0).fileSize()).isEqualTo(6);

        scan(true);
        assertThat(scanner.status(mountId).updated()).isEqualTo(1);
        assertThat(mediaItemRepository.findInDir(mountId, "/2025").get(0).fileSize()).isEqualTo(9);
    }

    @Test
    void fullScanIsIdempotentForItems() throws Exception {
        write("2026/a.jpg");
        write("2026/b.jpg");
        scan(true);
        List<String> paths = relPaths();
        scan(true);
        assertThat(relPaths()).isEqualTo(paths);
        assertThat(scanner.status(mountId).added()).isZero();
    }

    @Test
    void migrationBackfillsParentPathAndUniqueIndex() throws Exception {
        Path deep = write("2027/a.jpg");
        Path top = write("b.jpg");
        LocalDateTime deepMtime = LocalDateTime.ofInstant(Files.getLastModifiedTime(deep).toInstant(),
                java.time.ZoneId.systemDefault()).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        LocalDateTime topMtime = LocalDateTime.ofInstant(Files.getLastModifiedTime(top).toInstant(),
                java.time.ZoneId.systemDefault()).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);

        // 旧库的真实情况：唯一索引缺失（ddl-auto=update 不会补），先把它去掉再造重复行
        jdbcTemplate.execute("drop index if exists idx_media_mount_rel");
        // 模拟旧库：有 rel_path 没有 parent_path
        mediaItemRepository.save(oldRow("/2027/a.jpg", "a.jpg", 6, deepMtime));
        mediaItemRepository.save(oldRow("/b.jpg", "b.jpg", 6, topMtime));
        // 模拟历史重复行
        mediaItemRepository.save(oldRow("/2027/a.jpg", "a.jpg", 6, deepMtime));
        assertThat(indexExists("idx_media_mount_rel")).isFalse();

        migration.migrate();

        assertThat(mediaItemRepository.findRelPaths(mountId))
                .as("重复行被清理").containsExactlyInAnyOrder("/2027/a.jpg", "/b.jpg");
        assertThat(mediaItemRepository.findInDir(mountId, "/2027")).hasSize(1);
        assertThat(mediaItemRepository.findInDir(mountId, "/")).hasSize(1);

        // 回填后的 key 必须与扫描器的目录 key 一致：全量扫描不应再把已有条目当新增
        scan(true);
        MediaScanner.ScanStatus status = scanner.status(mountId);
        assertThat(status.added()).isZero();
        assertThat(status.updated()).isZero();
        assertThat(mediaItemRepository.findRelPaths(mountId)).hasSize(2);

        assertThat(indexExists("idx_media_mount_rel")).as("ddl-auto=update 不会建 unique 索引，需迁移补上").isTrue();
        assertThat(indexExists("idx_media_dir_mount_rel")).isTrue();
    }

    /**
     * 扩展名会说谎（扫到的库里有 .png 其实是 HEIC），mime_type 必须按魔数写，
     * 否则 /api/fs/view 会误判成“浏览器能解”而直接给原图，点开仍是一片空白。
     */
    @Test
    void mimeTypeComesFromMagicBytesNotExtension() throws Exception {
        byte[] heic = new byte[64];
        System.arraycopy(new byte[]{0, 0, 0, 0x1c, 'f', 't', 'y', 'p'}, 0, heic, 0, 8);
        System.arraycopy("heic".getBytes(), 0, heic, 8, 4);
        Files.write(root.resolve("comment.png"), heic);
        Files.write(root.resolve("real.jpg"), new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2});

        scan(true);

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "select kind, mime_type, meta_version from media_item where rel_path = '/comment.png'");
        assertThat(row.get("mime_type")).isEqualTo("image/heic");
        assertThat(row.get("kind")).isEqualTo("image");
        assertThat(row.get("meta_version")).isEqualTo(MediaMetadataReader.READER_VERSION);
        assertThat(jdbcTemplate.queryForObject(
                "select mime_type from media_item where rel_path = '/real.jpg'", String.class))
                .isEqualTo("image/jpeg");
    }

    /**
     * 解析规则升级后（meta_version 落后）的行应当重读一次，且不会每轮重读。
     * 这里用全量扫描，因为目录指纹未变的目录会被整目录跳过。
     */
    @Test
    void staleMetaVersionTriggersOneTimeReread() throws Exception {
        write("2024/a.jpg");
        scan(true);
        assertThat(jdbcTemplate.queryForObject("select meta_version from media_item", Integer.class))
                .isEqualTo(MediaMetadataReader.READER_VERSION);

        jdbcTemplate.update("update media_item set meta_version = 1");
        scan(true);
        assertThat(scanner.status(mountId).updated()).as("旧版本行重读一次").isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("select meta_version from media_item", Integer.class))
                .isEqualTo(MediaMetadataReader.READER_VERSION);

        scan(true);
        assertThat(scanner.status(mountId).updated()).as("版本已追平，不再反复重读").isZero();
    }

    /**
     * 事件触发的子树同步：新增文件不等定时扫描即可进索引。
     * syncWatchedDir 扫的是后台单线程队列，这里轮询等待而不是再跑一轮扫描，
     * 避免“靠下一轮扫描才能看到”掩盖事件同步本身失效。
     */
    @Test
    void watchedDirSyncPicksUpNewFilesImmediately() throws Exception {
        write("2024/a.jpg");
        scan();
        assertThat(relPaths()).containsExactly("/2024/a.jpg");

        write("2024/new.jpg");
        scanner.syncWatchedDir(mountId, "/2024");
        awaitRelPaths(List.of("/2024/a.jpg", "/2024/new.jpg"));
    }

    /** 整个子目录被删除后，同步其父目录应一并清理条目与目录指纹 */
    @Test
    void subtreeSyncCleansDeletedDirectory() throws Exception {
        write("2024/a.jpg");
        write("2024/sub/b.jpg");
        scan();
        assertThat(relPaths()).hasSize(2);

        Files.delete(root.resolve("2024/sub/b.jpg"));
        Files.delete(root.resolve("2024/sub"));
        scanner.syncWatchedDir(mountId, "/2024");

        awaitRelPaths(List.of("/2024/a.jpg"));
        assertThat(dirStateRepository.findSnapshots(mountId).stream().map(DirSnapshot::relPath))
                .as("消失目录的指纹也要删除")
                .doesNotContain("/2024/sub");
    }

    /**
     * 历史遗留的重复行（旧版本未建成 unique 索引）必须收敛成一行，收敛后 unique 索引才能重建，
     * 重建后再扫一轮也不能顶碎约束。
     */
    @Test
    void duplicateRowsAreReconciledWithoutBreakingTheScan() throws Exception {
        write("2024/a.jpg");
        write("2024/b.jpg");
        scan();

        // 模拟迁移前的库：去掉唯一索引后插入一条同 rel_path 的重复行
        jdbcTemplate.execute("DROP INDEX IF EXISTS idx_media_mount_rel");
        java.util.Map<String, Object> row = jdbcTemplate.queryForMap(
                "select mount_id, rel_path, name, kind, mime_type, parent_path, file_size, file_modified, "
                        + "taken_at, taken_source, width, height, duration_ms from media_item where rel_path = '/2024/a.jpg'");
        jdbcTemplate.update("insert into media_item (mount_id, rel_path, name, kind, mime_type, parent_path, "
                        + "file_size, file_modified, taken_at, taken_source, width, height, duration_ms) "
                        + "values (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                row.get("mount_id"), row.get("rel_path"), row.get("name"), row.get("kind"), row.get("mime_type"),
                row.get("parent_path"), row.get("file_size"), row.get("file_modified"), row.get("taken_at"),
                row.get("taken_source"), row.get("width"), row.get("height"), row.get("duration_ms"));
        assertThat(countRows("/2024/a.jpg")).as("有重复行时 unique 索引建不起来").isEqualTo(2);

        // 指纹认为目录未变更，需要全量比对才会发现重复行
        scan(true);

        assertThat(countRows("/2024/a.jpg")).as("重复行应只留一条").isEqualTo(1);
        assertThat(scanner.status(mountId).phase()).as("扫描不得因重复行失败").isEqualTo("completed");
        assertThat(relPaths()).containsExactlyInAnyOrder("/2024/a.jpg", "/2024/b.jpg");

        // 收敛后才能重建唯一索引（迁移就是这么做的）；重建后再扫一轮，确认写入不会顶碎约束
        jdbcTemplate.execute("CREATE UNIQUE INDEX idx_media_mount_rel ON media_item (mount_id, rel_path)");
        assertThat(indexExists("idx_media_mount_rel")).isTrue();
        scan(true);
        assertThat(scanner.status(mountId).phase()).as("索引就位后重复扫描不能失败").isEqualTo("completed");
        assertThat(relPaths()).containsExactlyInAnyOrder("/2024/a.jpg", "/2024/b.jpg");
    }

    /** 事件同步必须更新目录指纹，而且反复触发同一目录不能顶碎 (mount_id, rel_path) 唯一索引 */
    @Test
    void repeatedWatchedDirSyncUpdatesFingerprintInsteadOfInserting() throws Exception {
        write("2024/a.jpg");
        scan();
        assertThat(snapshot("/2024").entryCount()).isEqualTo(1);

        write("2024/b.jpg");
        scanner.syncWatchedDir(mountId, "/2024");
        awaitRelPaths(List.of("/2024/a.jpg", "/2024/b.jpg"));
        assertThat(snapshot("/2024").entryCount()).as("指纹要随之更新").isEqualTo(2);

        // 再来一次（模拟第二个事件批次）：不应新增指纹行，也不应抛唯一约束
        write("2024/c.jpg");
        scanner.syncWatchedDir(mountId, "/2024");
        awaitRelPaths(List.of("/2024/a.jpg", "/2024/b.jpg", "/2024/c.jpg"));
        assertThat(snapshot("/2024").entryCount()).isEqualTo(3);
        assertThat(dirStateRepository.findSnapshots(mountId).stream().map(DirSnapshot::relPath))
                .containsExactlyInAnyOrder("/", "/2024");
    }

    /**
     * 同步根目录时会下钻到子孙目录，必须一并载入它们的指纹；
     * 否则子目录指纹会被当成新行插入，顶碎 (mount_id, rel_path) 唯一索引，指纹从此永不更新。
     */
    @Test
    void rootSubtreeSyncCarriesChildFingerprints() throws Exception {
        write("2024/a.jpg");
        write("deep/2024/b.jpg");
        scan();

        write("deep/2024/c.jpg");
        scanner.syncWatchedDir(mountId, "/");

        awaitRelPaths(List.of("/2024/a.jpg", "/deep/2024/b.jpg", "/deep/2024/c.jpg"));
        assertThat(snapshot("/deep/2024").entryCount())
                .as("子目录指纹要是更新而不是插入失败").isEqualTo(2);
        assertThat(dirStateRepository.findSnapshots(mountId).stream().map(DirSnapshot::relPath))
                .containsExactlyInAnyOrder("/", "/2024", "/deep", "/deep/2024");
    }

    /** 旧版本以 mtime 兜底的行，文件名带日期时应在下一轮扫描自动升级，不需要清库重建 */
    @Test
    void upgradesMtimeRowsWhenFileNameHasDate() throws Exception {
        Path file = write("2024/IMG_20240102_030405.jpg");
        LocalDateTime mtime = LocalDateTime.ofInstant(Files.getLastModifiedTime(file).toInstant(),
                java.time.ZoneId.systemDefault()).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        MediaItem legacy = oldRow("/2024/IMG_20240102_030405.jpg", "IMG_20240102_030405.jpg", 6, mtime);
        legacy.setParentPath("/2024");
        mediaItemRepository.save(legacy);

        scan();

        List<MediaIndexRow> rows = mediaItemRepository.findInDir(mountId, "/2024");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).takenSource()).as("文件名日期应取代 mtime 兜底").isEqualTo("filename");
        assertThat(rows.get(0).takenAt()).isEqualTo(LocalDateTime.of(2024, 1, 2, 3, 4, 5));

        scan();
        assertThat(scanner.status(mountId).updated()).as("升级后不应反复重算").isZero();
    }

    /** 时间轴按日统计（前端可拖动时间轴的定位数据） */
    @Test
    void timelineCountsByDay() throws Exception {
        write("2024/IMG_20240102_030405.jpg");
        write("2024/IMG_20240203_040506.jpg");
        write("2024/IMG_20231231_235959.jpg");
        scan();

        List<MediaItemRepository.DayCount> days = mediaItemRepository.countByDay("all", mountId);
        assertThat(days).extracting(MediaItemRepository.DayCount::date)
                .containsExactly("2024-02-03", "2024-01-02", "2023-12-31");
        assertThat(days).extracting(MediaItemRepository.DayCount::count).containsOnly(1L);
    }

    private DirSnapshot snapshot(String relDir) {
        return dirStateRepository.findSnapshots(mountId).stream()
                .filter(d -> relDir.equals(d.relPath())).findFirst().orElse(null);
    }

    private int countRows(String rel) {
        Integer n = jdbcTemplate.queryForObject("select count(*) from media_item where rel_path = ?",
                Integer.class, rel);
        return n == null ? 0 : n;
    }

    private MediaItem oldRow(String rel, String name, long size, LocalDateTime mtime) {
        MediaItem item = new MediaItem();
        item.setMountId(mountId);
        item.setRelPath(rel);
        item.setName(name);
        item.setKind("image");
        item.setMimeType("image/jpeg");
        item.setFileSize(size);
        item.setFileModified(mtime);
        item.setTakenAt(mtime);
        item.setTakenSource("mtime");
        // 本用例只关心 parent_path 回填与索引，给旧行打上当前版本戳，
        // 免得“无版本戳”触发的重读干扰 updated/added 断言（重读本身另有专测）
        item.setMetaVersion(MediaMetadataReader.READER_VERSION);
        return item;
    }

    private boolean indexExists(String name) {
        Integer n = jdbcTemplate.queryForObject(
                "select count(*) from sqlite_master where type = 'index' and name = ?",
                Integer.class, name);
        return n != null && n > 0;
    }

    private Path write(String relative) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.write(file, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3});
        return file;
    }

    private List<String> relPaths() {
        return mediaItemRepository.findRelPaths(mountId);
    }

    /** 等待后台同步把索引变成期望状态（syncWatchedDir 是异步提交的） */
    private void awaitRelPaths(List<String> expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            if (relPaths().equals(expected)) {
                return;
            }
            Thread.sleep(100);
        }
        assertThat(relPaths()).isEqualTo(expected);
    }

    private void scan() throws InterruptedException {
        scan(false);
    }

    private void scan(boolean full) throws InterruptedException {
        assertThat(scanner.scanAsync(mountId, full)).isTrue();
        long deadline = System.currentTimeMillis() + 30_000;
        while (scanner.isRunning(mountId) && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertThat(scanner.isRunning(mountId)).as("扫描超时").isFalse();
        assertThat(scanner.status(mountId).phase()).isEqualTo("completed");
    }
}
