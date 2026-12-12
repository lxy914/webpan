package com.liuxy.webpan.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

/**
 * 启动期结构升级：替代旧 Hibernate {@code ddl-auto=update} 的补列能力。
 * <p>
 * schema.sql 只负责幂等建表/建索引（create ... if not exists），但 SQLite 没有
 * "alter table add column if not exists"，所以历史版本新增的列由本类检查后补齐。
 * 注入 JdbcClient，Spring Boot 会保证在 schema.sql 脚本执行之后再初始化本 bean；
 * 即使个别顺序异常，所有动作也可跳过（表不存在时），由 MediaIndexMigration 在扫描时兜底建索引。
 */
@Component
public class SchemaUpgrade {

    private static final Logger log = LoggerFactory.getLogger(SchemaUpgrade.class);

    private final JdbcClient client;

    public SchemaUpgrade(JdbcClient client) {
        this.client = client;
    }

    @PostConstruct
    void upgrade() {
        addColumnIfMissing("media_item", "parent_path", "varchar(1024)");
        addColumnIfMissing("media_item", "orientation", "integer");
        addColumnIfMissing("media_item", "meta_version", "integer");
        addColumnIfMissing("mount", "last_full_sweep_at", "timestamp");
        addColumnIfMissing("upload_session", "mtime", "bigint");
        addColumnIfMissing("share", "access_code", "varchar(64)");

        // parent_path 补列之后才能建该索引
        try {
            client.sql("create index if not exists idx_media_mount_parent on media_item (mount_id, parent_path)")
                    .update();
        } catch (Exception e) {
            log.warn("创建索引 idx_media_mount_parent 失败（表可能尚未建立）: {}", e.getMessage());
        }
    }

    private void addColumnIfMissing(String table, String column, String type) {
        try {
            Long count = client.sql("select count(*) from pragma_table_info(:table) where name = :column")
                    .param("table", table).param("column", column)
                    .query(Long.class).single();
            if (count == null || count == 0) {
                client.sql("alter table " + table + " add column " + column + " " + type).update();
                log.info("数据库升级：{}.{} 列已追加", table, column);
            }
        } catch (Exception e) {
            // 表不存在（全新库且脚本尚未执行）或并发升级：留给 schema.sql / 下次启动
            log.debug("检查列 {}.{} 失败: {}", table, column, e.getMessage());
        }
    }
}
