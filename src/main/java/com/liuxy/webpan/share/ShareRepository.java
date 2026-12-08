package com.liuxy.webpan.share;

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
public class ShareRepository {

    private static final String COLUMNS =
            "id, token, virtual_path, file_name, directory, created_at, expires_at, access_code, download_count";

    private static final RowMapper<Share> MAPPER = (rs, n) -> {
        Share share = new Share();
        share.setId(rs.getLong("id"));
        share.setToken(rs.getString("token"));
        share.setVirtualPath(rs.getString("virtual_path"));
        share.setFileName(rs.getString("file_name"));
        share.setDirectory(rs.getInt("directory") != 0);
        share.setCreatedAt(SqlTime.getNullable(rs, "created_at"));
        share.setExpiresAt(SqlTime.getNullable(rs, "expires_at"));
        share.setAccessCode(rs.getString("access_code"));
        share.setDownloadCount(rs.getLong("download_count"));
        return share;
    };

    private final JdbcClient client;
    private final JdbcTemplate jdbc;

    public ShareRepository(JdbcClient client, JdbcTemplate jdbc) {
        this.client = client;
        this.jdbc = jdbc;
    }

    public Optional<Share> findByToken(String token) {
        return client.sql("select " + COLUMNS + " from share where token = :token")
                .param("token", token).query(MAPPER).optional();
    }

    public List<Share> findAllByOrderByCreatedAtDesc() {
        return client.sql("select " + COLUMNS + " from share order by created_at desc").query(MAPPER).list();
    }

    public void save(Share share) {
        if (share.getId() == null) {
            KeyHolder keys = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "insert into share (token, virtual_path, file_name, directory, created_at, expires_at, "
                                + "access_code, download_count) values (?, ?, ?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, share.getToken());
                ps.setString(2, share.getVirtualPath());
                ps.setString(3, share.getFileName());
                ps.setInt(4, share.isDirectory() ? 1 : 0);
                ps.setLong(5, SqlTime.toMillis(share.getCreatedAt()));
                setNullableLong(ps, 6, SqlTime.toMillis(share.getExpiresAt()));
                ps.setString(7, share.getAccessCode());
                ps.setLong(8, share.getDownloadCount());
                return ps;
            }, keys);
            Number key = keys.getKey();
            if (key != null) {
                share.setId(key.longValue());
            }
        } else {
            jdbc.update("update share set token = ?, virtual_path = ?, file_name = ?, directory = ?, "
                            + "created_at = ?, expires_at = ?, access_code = ?, download_count = ? where id = ?",
                    share.getToken(), share.getVirtualPath(), share.getFileName(),
                    share.isDirectory() ? 1 : 0, SqlTime.toMillis(share.getCreatedAt()),
                    SqlTime.toMillis(share.getExpiresAt()), share.getAccessCode(),
                    share.getDownloadCount(), share.getId());
        }
    }

    public void deleteById(long id) {
        client.sql("delete from share where id = :id").param("id", id).update();
    }

    /** 删除某个虚拟路径（含子路径）上的全部分享；prefix 由调用方拼成 path + '/%' */
    public int deleteByPath(String virtualPath, String prefix) {
        return client.sql("delete from share where virtual_path = :vp or virtual_path like :prefix")
                .param("vp", virtualPath).param("prefix", prefix).update();
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }
}
