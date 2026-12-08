package com.liuxy.webpan.mount;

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
import java.util.List;
import java.util.Optional;

@Repository
public class MountRepository {

    private static final String COLUMNS =
            "id, name, physical_path, virtual_path, album_enabled, sort_order, last_scan_at, last_full_sweep_at, created_at";

    private static final RowMapper<Mount> MAPPER = (rs, n) -> {
        Mount mount = new Mount();
        mount.setId(rs.getLong("id"));
        mount.setName(rs.getString("name"));
        mount.setPhysicalPath(rs.getString("physical_path"));
        mount.setVirtualPath(rs.getString("virtual_path"));
        mount.setAlbumEnabled(rs.getInt("album_enabled") != 0);
        mount.setSortOrder(rs.getInt("sort_order"));
        mount.setLastScanAt(SqlTime.getNullable(rs, "last_scan_at"));
        mount.setLastFullSweepAt(SqlTime.getNullable(rs, "last_full_sweep_at"));
        mount.setCreatedAt(SqlTime.fromMillis(rs.getLong("created_at")));
        return mount;
    };

    private final JdbcClient client;
    private final JdbcTemplate jdbc;

    public MountRepository(JdbcClient client, JdbcTemplate jdbc) {
        this.client = client;
        this.jdbc = jdbc;
    }

    public List<Mount> findAll() {
        return client.sql("select " + COLUMNS + " from mount").query(MAPPER).list();
    }

    public List<Mount> findAllByOrderBySortOrderAscIdAsc() {
        return client.sql("select " + COLUMNS + " from mount order by sort_order, id").query(MAPPER).list();
    }

    public Optional<Mount> findById(Long id) {
        return client.sql("select " + COLUMNS + " from mount where id = :id")
                .param("id", id).query(MAPPER).optional();
    }

    /** id 为空时插入并回填自增主键，否则按主键整行更新 */
    public void save(Mount mount) {
        if (mount.getId() == null) {
            KeyHolder keys = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "insert into mount (name, physical_path, virtual_path, album_enabled, sort_order, "
                                + "last_scan_at, last_full_sweep_at, created_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, mount.getName());
                ps.setString(2, mount.getPhysicalPath());
                ps.setString(3, mount.getVirtualPath());
                ps.setInt(4, mount.isAlbumEnabled() ? 1 : 0);
                ps.setInt(5, mount.getSortOrder());
                setNullableLong(ps, 6, SqlTime.toMillis(mount.getLastScanAt()));
                setNullableLong(ps, 7, SqlTime.toMillis(mount.getLastFullSweepAt()));
                ps.setLong(8, SqlTime.toMillis(mount.getCreatedAt()));
                return ps;
            }, keys);
            Number key = keys.getKey();
            if (key != null) {
                mount.setId(key.longValue());
            }
        } else {
            jdbc.update("update mount set name = ?, physical_path = ?, virtual_path = ?, album_enabled = ?, "
                            + "sort_order = ?, last_scan_at = ?, last_full_sweep_at = ? where id = ?",
                    mount.getName(), mount.getPhysicalPath(), mount.getVirtualPath(),
                    mount.isAlbumEnabled() ? 1 : 0, mount.getSortOrder(),
                    SqlTime.toMillis(mount.getLastScanAt()), SqlTime.toMillis(mount.getLastFullSweepAt()),
                    mount.getId());
        }
    }

    public void delete(Mount mount) {
        if (mount.getId() != null) {
            deleteById(mount.getId());
        }
    }

    public void deleteById(Long id) {
        client.sql("delete from mount where id = :id").param("id", id).update();
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }
}
