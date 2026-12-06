package com.liuxy.webpan.album;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 相册索引的启动期维护，只做一次：
 *
 * <ol>
 *   <li>回填 {@code media_item.parent_path}（老库升级新增的列，按目录增量比对依赖它）；</li>
 *   <li>清理同一挂载下同一相对路径的重复行；</li>
 *   <li>建立唯一索引。</li>
 * </ol>
 *
 * 第 3 步必须用 SQL 手工做：实测既有库中 {@code @Index(unique = true)} 声明的
 * {@code idx_media_mount_rel} 根本没有被建出来——Hibernate 的 {@code ddl-auto=update}
 * 只会为新建表发出建表语句与普通索引，已存在表上的 unique 索引会被跳过。
 * 缺少该唯一约束时，重复行可以无声写入并使按目录比对留下永久悬挂的旧行。
 * <p>不变量：本类跑完后同一 (mount_id, rel_path) 只会有一行。运行期按目录比对时若仍发现重复行
 * （例如索引创建失败），也会就地收敛为最大 id 的一行并记日志，不会因此让整轮扫描失败。
 */
@Component
public class MediaIndexMigration {

    private static final Logger log = LoggerFactory.getLogger(MediaIndexMigration.class);

    private final JdbcTemplate jdbc;
    private final AtomicBoolean done = new AtomicBoolean();

    public MediaIndexMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 进程内只跑一次；失败时允许下个周期重试 */
    public boolean migrateOnce() {
        if (done.get()) {
            return true;
        }
        if (!migrate()) {
            return false;
        }
        done.set(true);
        return true;
    }

    /** 各项操作均为幂等（null 行回填、重复行清理、create index if not exists），便于测试直接调用 */
    public boolean migrate() {
        try {
            int backfilled = jdbc.update("update media_item set parent_path = case "
                    + "when length(rel_path) = length(name) + 1 then '/' "
                    + "else substr(rel_path, 1, length(rel_path) - length(name) - 1) end "
                    + "where parent_path is null");
            if (backfilled > 0) {
                log.info("回填 media_item.parent_path: {} 行", backfilled);
            }

            Integer dupGroups = jdbc.queryForObject(
                    "select count(*) from (select 1 from media_item group by mount_id, rel_path having count(*) > 1)",
                    Integer.class);
            if (dupGroups != null && dupGroups > 0) {
                int removed = jdbc.update("delete from media_item where id not in "
                        + "(select max(id) from media_item group by mount_id, rel_path)");
                log.warn("清理媒体索引重复路径 {} 组，删除 {} 行", dupGroups, removed);
            }

            createIndex("idx_media_mount_rel", "media_item", "mount_id, rel_path", true);
            createIndex("idx_media_mount_parent", "media_item", "mount_id, parent_path", false);
            createIndex("idx_media_taken", "media_item", "taken_at, id", false);
            createIndex("idx_media_dir_mount_rel", "media_dir_state", "mount_id, rel_path", true);
            return true;
        } catch (Exception e) {
            log.error("相册索引维护失败，本轮扫描将中止", e);
            return false;
        }
    }

    private void createIndex(String name, String table, String columns, boolean unique) {
        try {
            jdbc.execute("create " + (unique ? "unique " : "") + "index if not exists "
                    + name + " on " + table + " (" + columns + ")");
        } catch (Exception e) {
            // 唯一索引可能因残留重复行创建失败：退化为普通索引，不阻塞扫描
            log.warn("创建索引 {} 失败（{}），尝试普通索引", name, e.getMessage());
            try {
                jdbc.execute("create index if not exists " + name + " on " + table + " (" + columns + ")");
            } catch (Exception ignored) {
                log.warn("普通索引 {} 也创建失败", name);
            }
        }
    }
}
