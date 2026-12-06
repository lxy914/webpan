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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 目录指纹增量扫描的行为测试：未变更的目录不产生任何写入，新增/删除只影响所在目录，
 * 整个目录消失时清理其条目与指纹。
 */
@SpringBootTest(properties = {
        "webpan.data-dir=./target/test-data",
        "webpan.album-auto-scan=false",
        "webpan.album-periodic-scan=false",
        "webpan.album-pregenerate-thumbnails=false"
})
class MediaScannerTest {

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
