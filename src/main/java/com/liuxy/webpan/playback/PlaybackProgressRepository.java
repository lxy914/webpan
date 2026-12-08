package com.liuxy.webpan.playback;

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
import java.util.Optional;

@Repository
public class PlaybackProgressRepository {

    private static final String COLUMNS = "id, virtual_path, position_ms, duration_ms, updated_at";

    private static final RowMapper<PlaybackProgress> MAPPER = (rs, n) -> {
        PlaybackProgress progress = new PlaybackProgress();
        progress.setId(rs.getLong("id"));
        progress.setVirtualPath(rs.getString("virtual_path"));
        progress.setPositionMs(rs.getLong("position_ms"));
        long duration = rs.getLong("duration_ms");
        progress.setDurationMs(rs.wasNull() ? null : duration);
        progress.setUpdatedAt(SqlTime.getNullable(rs, "updated_at"));
        return progress;
    };

    private final JdbcClient client;
    private final JdbcTemplate jdbc;

    public PlaybackProgressRepository(JdbcClient client, JdbcTemplate jdbc) {
        this.client = client;
        this.jdbc = jdbc;
    }

    public Optional<PlaybackProgress> findByVirtualPath(String virtualPath) {
        return client.sql("select " + COLUMNS + " from playback_progress where virtual_path = :vp order by id limit 1")
                .param("vp", virtualPath).query(MAPPER).optional();
    }

    public void save(PlaybackProgress progress) {
        if (progress.getId() == null) {
            KeyHolder keys = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "insert into playback_progress (virtual_path, position_ms, duration_ms, updated_at) "
                                + "values (?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, progress.getVirtualPath());
                ps.setLong(2, progress.getPositionMs());
                setNullableLong(ps, 3, progress.getDurationMs());
                ps.setLong(4, SqlTime.toMillis(progress.getUpdatedAt()));
                return ps;
            }, keys);
            Number key = keys.getKey();
            if (key != null) {
                progress.setId(key.longValue());
            }
        } else {
            jdbc.update("update playback_progress set virtual_path = ?, position_ms = ?, duration_ms = ?, "
                            + "updated_at = ? where id = ?",
                    progress.getVirtualPath(), progress.getPositionMs(), progress.getDurationMs(),
                    SqlTime.toMillis(progress.getUpdatedAt()), progress.getId());
        }
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }
}
