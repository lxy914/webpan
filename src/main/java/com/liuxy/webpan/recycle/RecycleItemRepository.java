package com.liuxy.webpan.recycle;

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
import java.util.List;
import java.util.Optional;

@Repository
public class RecycleItemRepository {

    private static final String COLUMNS =
            "id, mount_id, rel_path, name, directory, size, deleted_at, recycle_path";

    private static final RowMapper<RecycleItem> MAPPER = (rs, n) -> {
        RecycleItem item = new RecycleItem();
        item.setId(rs.getLong("id"));
        item.setMountId(rs.getLong("mount_id"));
        item.setRelPath(rs.getString("rel_path"));
        item.setName(rs.getString("name"));
        item.setDirectory(rs.getInt("directory") != 0);
        item.setSize(rs.getLong("size"));
        item.setDeletedAt(SqlTime.getNullable(rs, "deleted_at"));
        item.setRecyclePath(rs.getString("recycle_path"));
        return item;
    };

    private final JdbcClient client;
    private final JdbcTemplate jdbc;

    public RecycleItemRepository(JdbcClient client, JdbcTemplate jdbc) {
        this.client = client;
        this.jdbc = jdbc;
    }

    public void save(RecycleItem item) {
        if (item.getId() == null) {
            KeyHolder keys = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "insert into recycle_item (mount_id, rel_path, name, directory, size, deleted_at, recycle_path) "
                                + "values (?, ?, ?, ?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS);
                ps.setLong(1, item.getMountId());
                ps.setString(2, item.getRelPath());
                ps.setString(3, item.getName());
                ps.setInt(4, item.isDirectory() ? 1 : 0);
                ps.setLong(5, item.getSize());
                ps.setLong(6, SqlTime.toMillis(item.getDeletedAt()));
                ps.setString(7, item.getRecyclePath());
                return ps;
            }, keys);
            Number key = keys.getKey();
            if (key != null) {
                item.setId(key.longValue());
            }
        } else {
            jdbc.update("update recycle_item set mount_id = ?, rel_path = ?, name = ?, directory = ?, "
                            + "size = ?, deleted_at = ?, recycle_path = ? where id = ?",
                    item.getMountId(), item.getRelPath(), item.getName(), item.isDirectory() ? 1 : 0,
                    item.getSize(), SqlTime.toMillis(item.getDeletedAt()), item.getRecyclePath(), item.getId());
        }
    }

    public Optional<RecycleItem> findById(long id) {
        return client.sql("select " + COLUMNS + " from recycle_item where id = :id")
                .param("id", id).query(MAPPER).optional();
    }

    public List<RecycleItem> findAll() {
        return client.sql("select " + COLUMNS + " from recycle_item").query(MAPPER).list();
    }

    public List<RecycleItem> findAllByOrderByDeletedAtDesc() {
        return client.sql("select " + COLUMNS + " from recycle_item order by deleted_at desc").query(MAPPER).list();
    }

    public List<RecycleItem> findByDeletedAtBefore(LocalDateTime time) {
        return client.sql("select " + COLUMNS + " from recycle_item where deleted_at < :t")
                .param("t", SqlTime.toMillis(time)).query(MAPPER).list();
    }

    public void delete(RecycleItem item) {
        if (item.getId() != null) {
            client.sql("delete from recycle_item where id = :id").param("id", item.getId()).update();
        }
    }
}
