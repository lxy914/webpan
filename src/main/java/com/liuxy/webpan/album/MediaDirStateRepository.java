package com.liuxy.webpan.album;

import com.liuxy.webpan.common.SqlTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

@Repository
public class MediaDirStateRepository {

    private static final RowMapper<DirSnapshot> MAPPER = (rs, n) -> new DirSnapshot(
            rs.getLong("id"),
            rs.getString("rel_path"),
            SqlTime.getNullable(rs, "dir_modified"),
            rs.getInt("entry_count"),
            rs.getInt("child_dir_count"));

    private final JdbcClient client;
    private final JdbcTemplate jdbc;

    public MediaDirStateRepository(JdbcClient client, JdbcTemplate jdbc) {
        this.client = client;
        this.jdbc = jdbc;
    }

    /** 一次性载入某挂载的全部目录指纹（目录数量远小于文件数量，可全量进内存） */
    public List<DirSnapshot> findSnapshots(long mountId) {
        return client.sql("select id, rel_path, dir_modified, entry_count, child_dir_count "
                        + "from media_dir_state where mount_id = :mountId")
                .param("mountId", mountId).query(MAPPER).list();
    }

    /** 载入某个目录及其子孙目录的指纹（prefix 由调用方做 LIKE 转义并用 '!' 转义符） */
    public List<DirSnapshot> findSnapshotsUnder(long mountId, String dir, String prefix) {
        return client.sql("select id, rel_path, dir_modified, entry_count, child_dir_count "
                        + "from media_dir_state where mount_id = :mountId "
                        + "and (rel_path = :dir or rel_path like :prefix escape '!')")
                .param("mountId", mountId).param("dir", dir).param("prefix", prefix)
                .query(MAPPER).list();
    }

    /** 定向更新快照，避免多余的读改 */
    public int touch(Long id, LocalDateTime dirModified, int entryCount, int childDirCount,
                     LocalDateTime checkedAt) {
        return client.sql("update media_dir_state set dir_modified = :dirModified, entry_count = :entryCount, "
                        + "child_dir_count = :childDirCount, checked_at = :checkedAt where id = :id")
                .param("dirModified", SqlTime.toMillis(dirModified))
                .param("entryCount", entryCount)
                .param("childDirCount", childDirCount)
                .param("checkedAt", SqlTime.toMillis(checkedAt))
                .param("id", id)
                .update();
    }

    public int deleteByMount(long mountId) {
        return client.sql("delete from media_dir_state where mount_id = :mountId")
                .param("mountId", mountId).update();
    }

    public int deleteByIds(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        return client.sql("delete from media_dir_state where id in (:ids)")
                .param("ids", ids).update();
    }

    /** 插入新目录指纹并回填主键 */
    public void save(MediaDirState state) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "insert into media_dir_state (mount_id, rel_path, dir_modified, entry_count, "
                            + "child_dir_count, checked_at) values (?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, state.getMountId());
            ps.setString(2, state.getRelPath());
            ps.setLong(3, SqlTime.toMillis(state.getDirModified()));
            ps.setInt(4, state.getEntryCount());
            ps.setInt(5, state.getChildDirCount());
            ps.setLong(6, SqlTime.toMillis(state.getCheckedAt()));
            return ps;
        }, keys);
        Number key = keys.getKey();
        if (key != null) {
            state.setId(key.longValue());
        }
    }
}
