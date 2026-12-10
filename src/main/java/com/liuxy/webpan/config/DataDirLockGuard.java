package com.liuxy.webpan.config;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * 启动时检测数据目录是否已被另一个 webpan 进程占用。
 * <p>
 * SQLite 允许多进程打开同一数据库，但写锁竞争会表现为
 * {@code SQLITE_BUSY: The database file is locked}——最常见的来源是
 * IDEA 调试实例与已部署的 jar/exe 同时运行。这里用文件锁探测并明确告警，
 * 把这一隐蔽问题变成启动日志里一眼可见的一行。
 * <p>
 * 只告警不阻止启动：同 JVM 内多个测试上下文、共享数据目录的调试用法
 * 不应被硬性拦下，真正的写保护由 SQLite 自身的锁与 busy_timeout 承担。
 */
@Component
public class DataDirLockGuard {

    private static final Logger log = LoggerFactory.getLogger(DataDirLockGuard.class);

    private final FileChannel channel;
    private final FileLock lock;

    public DataDirLockGuard(WebpanProperties props) {
        Path lockFile = props.dataPath().resolve("webpan.lock");
        FileChannel ch = null;
        FileLock acquired = null;
        try {
            ch = FileChannel.open(lockFile,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            acquired = ch.tryLock();
        } catch (OverlappingFileLockException e) {
            // 同一 JVM 内已被占用（多个 Spring 上下文指向同一数据目录）
            acquired = null;
        } catch (IOException e) {
            log.debug("无法创建数据目录锁文件 {}: {}", lockFile, e.getMessage());
        }
        this.channel = ch;
        this.lock = acquired;
        if (ch != null && acquired == null) {
            log.error("数据目录已被另一个 webpan 进程占用: {} —— 两个进程同时写库会出现 database is locked；"
                    + "若非有意，请先关闭另一个实例（IDEA 中的运行 / 残留的 jar 或 exe）", props.dataPath());
        }
    }

    @PreDestroy
    void release() {
        try {
            if (lock != null && lock.isValid()) {
                lock.release();
            }
            if (channel != null) {
                channel.close();
            }
        } catch (IOException ignored) {
            // 进程退出时由操作系统兜底释放
        }
    }
}
