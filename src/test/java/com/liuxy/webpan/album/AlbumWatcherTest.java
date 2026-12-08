package com.liuxy.webpan.album;

import com.liuxy.webpan.config.WebpanProperties;
import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.mount.MountRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 目录监听行为：注册生效后按目录归并事件再提交同步，预算用尽的深层目录不注册，
 * 取消监听与关闭开关后不再产生任何工作。
 * <p>
 * 使用真实的 WatchService 和临时目录，只把扫描器换成 mock——覆盖监听器自身逻辑，不依赖 Spring 上下文。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AlbumWatcherTest {

    @TempDir
    Path root;

    @Mock
    MediaScanner scanner;
    @Mock
    MountRepository mountRepository;

    private AlbumWatcher watcher;

    private static WebpanProperties props(boolean enabled, int maxDirs) {
        return new WebpanProperties("./target/watcher-unused", new WebpanProperties.Auth("admin", 5, 5), "ffmpeg",
                false, false, 600_000L, true, 720, 0, false, 30, 4, 0, enabled, maxDirs,
                4_194_304L);
    }

    private Mount mount(long id) {
        Mount mount = new Mount();
        mount.setId(id);
        mount.setName("m" + id);
        mount.setPhysicalPath(root.toString());
        mount.setVirtualPath("/m" + id);
        mount.setAlbumEnabled(true);
        return mount;
    }

    private void start(boolean enabled, int maxDirs, long... ids) {
        when(mountRepository.findAll()).thenReturn(List.of());
        for (long id : ids) {
            when(mountRepository.findById(id)).thenReturn(Optional.of(mount(id)));
        }
        watcher = new AlbumWatcher(scanner, mountRepository, props(enabled, maxDirs));
        watcher.start();
        for (long id : ids) {
            watcher.watch(id);
        }
    }

    /**
     * 注册在监听线程里异步完成，用反复写入直到看到同步调用来确认“已生效”。
     * 之后再静置一会儿，让探测文件引起的那次提交先落地，避免干扰后续断言。
     */
    private void awaitWatching(long mountId, Path dir) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        int probe = 0;
        while (System.currentTimeMillis() < deadline) {
            Files.write(dir.resolve("probe" + (probe++) + ".jpg"), new byte[]{1});
            Thread.sleep(300);
            try {
                verify(scanner, atLeastOnce()).syncWatchedDir(eq(mountId), anyString());
                Thread.sleep(1500);   // 等这一批事件对应的提交完成
                clearInvocations(scanner);
                return;
            } catch (AssertionError notYet) {
                // 尚未注册好，继续重试
            }
        }
        fail("目录监听未在预期时间内生效");
    }

    @Test
    void triggersResyncWhenRegisteredDirectoryChanges() throws Exception {
        Path dir = Files.createDirectories(root.resolve("shot"));
        start(true, 100, 7L);

        awaitWatching(7L, dir);
        Files.write(dir.resolve("later.jpg"), new byte[]{1, 2, 3});

        // 子目录变化的事件也会上冒到父目录（根目录收到 ENTRY_MODIFY(shot)），
        // 祖先合并后实际提交的是 "/"（递归覆盖整棵树），因此只断言同挂载的一次同步
        verify(scanner, after(6000).times(1)).syncWatchedDir(eq(7L), anyString());
    }

    /** 一次拷入大量文件只触发该目录的一次重新比对 */
    @Test
    void collapsesBurstIntoSingleDirectoryResync() throws Exception {
        Path dir = Files.createDirectories(root.resolve("burst"));
        start(true, 100, 8L);
        awaitWatching(8L, dir);

        for (int i = 0; i < 40; i++) {
            Files.write(dir.resolve("f" + i + ".jpg"), new byte[]{1, 2, 3});
        }

        // 合并后同挂载只提交一次（可能是 "/" 或 "/burst"，取决于哪个 key 先变脏）
        verify(scanner, after(6000).times(1)).syncWatchedDir(eq(8L), anyString());
        assertThat(Files.list(dir).count()).isGreaterThan(40);
    }

    /** 预算用尽后深层目录不注册，其变更不会（也不该）立即产生同步 */
    @Test
    void respectsDirectoryBudget() throws Exception {
        Path shallow = Files.createDirectories(root.resolve("top"));
        Path deep = Files.createDirectories(root.resolve("top/deep"));
        start(true, 2, 9L);   // 预算 2：根目录与 top，top/deep 轮不到

        awaitWatching(9L, shallow);
        for (int i = 0; i < 30; i++) {
            Files.write(deep.resolve("b" + i + ".jpg"), new byte[]{1});
        }

        verify(scanner, after(2500).never()).syncWatchedDir(eq(9L), eq("/top/deep"));
    }

    @Test
    void stopsAfterUnwatch() throws Exception {
        Path dir = Files.createDirectories(root.resolve("closed"));
        start(true, 100, 10L);
        awaitWatching(10L, dir);

        watcher.unwatch(10L);
        for (int i = 0; i < 20; i++) {
            Files.write(dir.resolve("y" + i + ".jpg"), new byte[]{1});
        }

        verify(scanner, after(2500).never()).syncWatchedDir(anyLong(), anyString());
    }

    @Test
    void doesNothingWhenDisabled() throws Exception {
        Files.createDirectories(root.resolve("any"));
        start(false, 100, 11L);

        verify(scanner, after(1500).never()).syncWatchedDir(anyLong(), anyString());
        verify(mountRepository, never()).findAll();
    }

    /** 事件风暴下父子目录同时变脏时只同步最上层，避免同一次变更被重复写库（SQLite 锁竞争） */
    @Test
    void mergesChildDirectoriesIntoAncestor() {
        List<AlbumWatcher.Watched> merged = AlbumWatcher.mergeAncestors(List.of(
                new AlbumWatcher.Watched(1, "/a/b"),
                new AlbumWatcher.Watched(1, "/a"),
                new AlbumWatcher.Watched(1, "/a/b/c"),
                new AlbumWatcher.Watched(1, "/ab"),
                new AlbumWatcher.Watched(2, "/a"),
                new AlbumWatcher.Watched(2, "/a/b")));
        assertThat(merged).containsExactlyInAnyOrder(
                new AlbumWatcher.Watched(1, "/a"),
                new AlbumWatcher.Watched(1, "/ab"),
                new AlbumWatcher.Watched(2, "/a"));
    }

    /** 根目录变脏时，同挂载下的整棵树合并为一次同步 */
    @Test
    void mergesEverythingUnderRoot() {
        List<AlbumWatcher.Watched> merged = AlbumWatcher.mergeAncestors(List.of(
                new AlbumWatcher.Watched(3, "/x"),
                new AlbumWatcher.Watched(3, "/y/z"),
                new AlbumWatcher.Watched(3, "/")));
        assertThat(merged).containsExactly(new AlbumWatcher.Watched(3, "/"));
    }

    @AfterEach
    void tearDown() {
        if (watcher != null) {
            watcher.stop();
        }
    }
}
