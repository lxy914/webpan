package com.liuxy.webpan.album;

import com.liuxy.webpan.common.SqlTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Repository
public class MediaItemRepository {

    private static final String COLUMNS = "id, mount_id, rel_path, parent_path, name, kind, mime_type, "
            + "file_size, file_modified, taken_at, taken_source, width, height, duration_ms, orientation, "
            + "meta_version";

    private static final String INSERT_SQL = "insert into media_item (mount_id, rel_path, parent_path, name, kind, "
            + "mime_type, file_size, file_modified, taken_at, taken_source, width, height, duration_ms, "
            + "orientation, meta_version) "
            + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final RowMapper<MediaItem> MAPPER = (rs, n) -> {
        MediaItem item = new MediaItem();
        item.setId(rs.getLong("id"));
        item.setMountId(rs.getLong("mount_id"));
        item.setRelPath(rs.getString("rel_path"));
        item.setParentPath(rs.getString("parent_path"));
        item.setName(rs.getString("name"));
        item.setKind(rs.getString("kind"));
        item.setMimeType(rs.getString("mime_type"));
        item.setFileSize(rs.getLong("file_size"));
        item.setFileModified(SqlTime.getNullable(rs, "file_modified"));
        item.setTakenAt(SqlTime.getNullable(rs, "taken_at"));
        item.setTakenSource(rs.getString("taken_source"));
        item.setWidth(nullableInt(rs, "width"));
        item.setHeight(nullableInt(rs, "height"));
        long duration = rs.getLong("duration_ms");
        item.setDurationMs(rs.wasNull() ? null : duration);
        item.setOrientation(nullableInt(rs, "orientation"));
        item.setMetaVersion(nullableInt(rs, "meta_version"));
        return item;
    };

    private final JdbcClient client;
    private final JdbcTemplate jdbc;

    public MediaItemRepository(JdbcClient client, JdbcTemplate jdbc) {
        this.client = client;
        this.jdbc = jdbc;
    }

    public long countByMountId(Long mountId) {
        return client.sql("select count(*) from media_item where mount_id = :mountId")
                .param("mountId", mountId).query(Long.class).single();
    }

    /** 一次分组查询得到各类型的条目数（替代逐类型的全表 count） */
    public Map<String, Long> countByKind() {
        Map<String, Long> result = new LinkedHashMap<>();
        client.sql("select kind, count(*) as n from media_item group by kind")
                .query((rs, n) -> Map.entry(rs.getString("kind"), rs.getLong("n")))
                .list().forEach(e -> result.put(e.getKey(), e.getValue()));
        return result;
    }

    /**
     * 一次分组查询得到各挂载的条目数。/api/mounts 会被前端轮询，
     * 逐挂载 count 会变成每个挂载一次索引扫描。
     */
    public Map<Long, Long> countByMount() {
        Map<Long, Long> result = new LinkedHashMap<>();
        client.sql("select mount_id, count(*) as n from media_item group by mount_id")
                .query((rs, n) -> Map.entry(rs.getLong("mount_id"), rs.getLong("n")))
                .list().forEach(e -> result.put(e.getKey(), e.getValue()));
        return result;
    }

    /** 时间轴的一个日分桶 */
    public record DayCount(String date, long count) {
    }

    /**
     * 按日统计条目数（相册可拖动时间轴用），返回倒序日期（YYYY-MM-DD）。
     * taken_at 以 epoch 毫秒存储，按本地时区取日期，与前端显示分组一致。
     */
    public List<DayCount> countByDay(String kind, Long mountId) {
        StringBuilder sql = new StringBuilder(
                "select strftime('%Y-%m-%d', taken_at / 1000, 'unixepoch', 'localtime') as day, "
                        + "count(*) as n from media_item where taken_at is not null");
        Map<String, Object> params = new LinkedHashMap<>();
        if (kind != null && !kind.isBlank() && !"all".equals(kind)) {
            sql.append(" and kind = :kind");
            params.put("kind", kind);
        }
        if (mountId != null) {
            sql.append(" and mount_id = :mountId");
            params.put("mountId", mountId);
        }
        sql.append(" group by day order by day desc");
        return client.sql(sql.toString()).params(params)
                .query((rs, n) -> new DayCount(rs.getString("day"), rs.getLong("n")))
                .list();
    }

    /** 该挂载已索引的全部相对路径（诊断与测试用） */
    public List<String> findRelPaths(long mountId) {
        return client.sql("select rel_path from media_item where mount_id = :mountId")
                .param("mountId", mountId).query(String.class).list();
    }

    /**
     * 载入某个目录直接包含的媒体条目（走 idx_media_mount_parent，只回一个目录的行）。
     * 用最小投影而非实体：避免一次比对把整目录实体都读出来。
     */
    public List<MediaIndexRow> findInDir(long mountId, String parentPath) {
        return client.sql("select id, name, file_size, file_modified, taken_at, taken_source, meta_version "
                        + "from media_item "
                        + "where mount_id = :mountId and parent_path = :parentPath")
                .param("mountId", mountId).param("parentPath", parentPath)
                .query((rs, n) -> new MediaIndexRow(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getLong("file_size"),
                        SqlTime.getNullable(rs, "file_modified"),
                        SqlTime.getNullable(rs, "taken_at"),
                        rs.getString("taken_source"),
                        nullableInt(rs, "meta_version")))
                .list();
    }

    /**
     * 相册时间线分页查询（取代原 Criteria 动态查询）。
     * 排序与游标语义见 AlbumController#items。
     */
    public List<MediaItem> findPage(int limit, String kind, Long mountId, LocalDateTime fromTime, Long fromId,
                                    LocalDateTime cursorT, Long cursorId, boolean newer) {
        StringBuilder sql = new StringBuilder("select " + COLUMNS + " from media_item");
        List<String> where = new ArrayList<>();
        Map<String, Object> params = new LinkedHashMap<>();
        if (kind != null && !kind.isBlank() && !"all".equals(kind)) {
            where.add("kind = :kind");
            params.put("kind", kind);
        }
        if (mountId != null) {
            where.add("mount_id = :mountId");
            params.put("mountId", mountId);
        }
        if (fromTime != null) {
            params.put("fromT", SqlTime.toMillis(fromTime));
            if (fromId != null) {
                where.add("(taken_at < :fromT or (taken_at = :fromT and id <= :fromId))");
                params.put("fromId", fromId);
            } else {
                where.add("taken_at < :fromT");
            }
        } else if (cursorT != null && cursorId != null) {
            params.put("cursorT", SqlTime.toMillis(cursorT));
            params.put("cursorId", cursorId);
            if (newer) {
                where.add("(taken_at > :cursorT or (taken_at = :cursorT and id > :cursorId))");
            } else {
                where.add("(taken_at < :cursorT or (taken_at = :cursorT and id < :cursorId))");
            }
        }
        if (!where.isEmpty()) {
            sql.append(" where ").append(String.join(" and ", where));
        }
        sql.append(newer ? " order by taken_at asc, id asc" : " order by taken_at desc, id desc");
        sql.append(" limit :limit");
        params.put("limit", limit);
        return client.sql(sql.toString()).params(params).query(MAPPER).list();
    }

    /** 定向更新变更条目：主键定位，1 条 UPDATE，不需要先 SELECT */
    public int updateIndex(Long id, String name, String kind, String mimeType, String parentPath,
                           long fileSize, LocalDateTime fileModified, LocalDateTime takenAt,
                           String takenSource, Integer width, Integer height, Long durationMs,
                           Integer orientation, Integer metaVersion) {
        return client.sql("update media_item set name = :name, kind = :kind, mime_type = :mimeType, "
                        + "parent_path = :parentPath, file_size = :fileSize, file_modified = :fileModified, "
                        + "taken_at = :takenAt, taken_source = :takenSource, width = :width, height = :height, "
                        + "duration_ms = :durationMs, orientation = :orientation, "
                        + "meta_version = :metaVersion where id = :id")
                .param("name", name)
                .param("kind", kind)
                .param("mimeType", mimeType)
                .param("parentPath", parentPath)
                .param("fileSize", fileSize)
                .param("fileModified", SqlTime.toMillis(fileModified))
                .param("takenAt", SqlTime.toMillis(takenAt))
                .param("takenSource", takenSource)
                .param("width", width)
                .param("height", height)
                .param("durationMs", durationMs)
                .param("orientation", orientation)
                .param("metaVersion", metaVersion)
                .param("id", id)
                .update();
    }

    /** 按主键批量删除已不存在的条目（分块由调用方控制，避免超出 SQLite 变量数上限） */
    public int deleteByIds(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        return client.sql("delete from media_item where id in (:ids)")
                .param("ids", ids).update();
    }

    /**
     * 删除整个目录（含子目录）下的媒体条目，用于清理已消失的目录。
     * prefix 需由调用方做 LIKE 转义并使用 '!' 作为转义符。
     */
    public int deleteUnderDir(long mountId, String dir, String prefix) {
        return client.sql("delete from media_item where mount_id = :mountId "
                        + "and (parent_path = :dir or parent_path like :prefix escape '!')")
                .param("mountId", mountId).param("dir", dir).param("prefix", prefix)
                .update();
    }

    public int deleteByMount(Long mountId) {
        return client.sql("delete from media_item where mount_id = :mountId")
                .param("mountId", mountId).update();
    }

    public int deleteByPathOrChildren(Long mountId, String rel, String relPrefix) {
        return client.sql("delete from media_item where mount_id = :mountId "
                        + "and (rel_path = :rel or rel_path like :relPrefix)")
                .param("mountId", mountId).param("rel", rel).param("relPrefix", relPrefix)
                .update();
    }

    /** parentPath 需要与 relPath 同步变更（移动文件时所在目录会变） */
    public int updateFile(Long mountId, String oldRel, String newRel, String newName, String newParent) {
        return client.sql("update media_item set rel_path = :newRel, name = :newName, parent_path = :newParent "
                        + "where mount_id = :mountId and rel_path = :oldRel")
                .param("mountId", mountId).param("oldRel", oldRel).param("newRel", newRel)
                .param("newName", newName).param("newParent", newParent)
                .update();
    }

    /** 目录整体移动/改名：所有子孙行的 relPath 与 parentPath 按同一规则前缀替换（cut 为 1-based 起点） */
    public int updateChildren(Long mountId, String newPrefix, int cut, String oldPrefix) {
        return client.sql("update media_item set rel_path = :newPrefix || substr(rel_path, :cut), "
                        + "parent_path = :newPrefix || substr(parent_path, :cut) "
                        + "where mount_id = :mountId and rel_path like :oldPrefix")
                .param("newPrefix", newPrefix).param("cut", cut)
                .param("mountId", mountId).param("oldPrefix", oldPrefix)
                .update();
    }

    /** 单条插入（测试与少量写入），回填自增主键 */
    public void save(MediaItem item) {
        if (item.getId() == null) {
            KeyHolder keys = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(INSERT_SQL, Statement.RETURN_GENERATED_KEYS);
                bindItem(ps, item);
                return ps;
            }, keys);
            Number key = keys.getKey();
            if (key != null) {
                item.setId(key.longValue());
            }
        } else {
            jdbc.update("update media_item set mount_id = ?, rel_path = ?, parent_path = ?, name = ?, kind = ?, "
                            + "mime_type = ?, file_size = ?, file_modified = ?, taken_at = ?, taken_source = ?, "
                            + "width = ?, height = ?, duration_ms = ?, orientation = ?, meta_version = ? where id = ?",
                    item.getMountId(), item.getRelPath(), item.getParentPath(), item.getName(), item.getKind(),
                    item.getMimeType(), item.getFileSize(), SqlTime.toMillis(item.getFileModified()),
                    SqlTime.toMillis(item.getTakenAt()), item.getTakenSource(), item.getWidth(), item.getHeight(),
                    item.getDurationMs(), item.getOrientation(), item.getMetaVersion(), item.getId());
        }
    }

    /** 批量插入新条目（扫描器按目录写入），不逐条回填主键 */
    public void saveAll(List<MediaItem> items) {
        if (items.isEmpty()) {
            return;
        }
        jdbc.batchUpdate(INSERT_SQL, items, 200, (ps, item) -> bindItem(ps, item));
    }

    private static void bindItem(PreparedStatement ps, MediaItem item) throws SQLException {
        ps.setLong(1, item.getMountId());
        ps.setString(2, item.getRelPath());
        ps.setString(3, item.getParentPath());
        ps.setString(4, item.getName());
        ps.setString(5, item.getKind());
        ps.setString(6, item.getMimeType());
        ps.setLong(7, item.getFileSize());
        setNullableLong(ps, 8, SqlTime.toMillis(item.getFileModified()));
        setNullableLong(ps, 9, SqlTime.toMillis(item.getTakenAt()));
        ps.setString(10, item.getTakenSource());
        setNullableInt(ps, 11, item.getWidth());
        setNullableInt(ps, 12, item.getHeight());
        setNullableLong(ps, 13, item.getDurationMs());
        setNullableInt(ps, 14, item.getOrientation());
        setNullableInt(ps, 15, item.getMetaVersion());
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    private static void setNullableInt(PreparedStatement ps, int index, Integer value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.INTEGER);
        } else {
            ps.setInt(index, value);
        }
    }

    private static Integer nullableInt(java.sql.ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }
}
