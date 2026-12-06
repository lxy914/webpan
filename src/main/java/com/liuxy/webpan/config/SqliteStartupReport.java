package com.liuxy.webpan.config;

import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;

/**
 * 启动后回报 SQLite 的实际运行参数。
 * <p>
 * journal_mode=WAL 是通过驱动属性下发的；若数据目录落在不支持共享内存的网络盘上，
 * SQLite 会静默留在回滚日志模式，此时读查询仍会被写事务堵住，日志里能直接看出来。
 */
@Component
public class SqliteStartupReport {

    private static final Logger log = LoggerFactory.getLogger(SqliteStartupReport.class);

    private final DataSource dataSource;
    private final JdbcTemplate jdbc;

    public SqliteStartupReport(DataSource dataSource, JdbcTemplate jdbc) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void report() {
        try {
            String mode = jdbc.queryForObject("PRAGMA journal_mode", String.class);
            Integer busy = jdbc.queryForObject("PRAGMA busy_timeout", Integer.class);
            Integer sync = jdbc.queryForObject("PRAGMA synchronous", Integer.class);
            int pool = dataSource instanceof HikariDataSource hikari ? hikari.getMaximumPoolSize() : -1;
            if ("wal".equalsIgnoreCase(mode)) {
                log.info("SQLite: journal_mode=wal busy_timeout={}ms synchronous={} pool={}", busy, sync, pool);
            } else {
                log.warn("SQLite 未能启用 WAL（当前 journal_mode={}）：读查询会被写事务阻塞，"
                        + "若数据目录在网络盘上属正常，否则请检查 webpan.data-dir", mode);
            }
        } catch (Exception e) {
            log.warn("读取 SQLite 运行参数失败: {}", e.getMessage());
        }
    }
}
