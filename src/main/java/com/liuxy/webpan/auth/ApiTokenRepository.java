package com.liuxy.webpan.auth;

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
public class ApiTokenRepository {

    private static final String COLUMNS = "id, name, token_hash, created_at, last_used_at";

    private static final RowMapper<ApiToken> MAPPER = (rs, n) -> {
        ApiToken token = new ApiToken();
        token.setId(rs.getLong("id"));
        token.setName(rs.getString("name"));
        token.setTokenHash(rs.getString("token_hash"));
        token.setCreatedAt(SqlTime.getNullable(rs, "created_at"));
        token.setLastUsedAt(SqlTime.getNullable(rs, "last_used_at"));
        return token;
    };

    private final JdbcClient client;
    private final JdbcTemplate jdbc;

    public ApiTokenRepository(JdbcClient client, JdbcTemplate jdbc) {
        this.client = client;
        this.jdbc = jdbc;
    }

    public Optional<ApiToken> findByTokenHash(String tokenHash) {
        return client.sql("select " + COLUMNS + " from api_token where token_hash = :hash")
                .param("hash", tokenHash).query(MAPPER).optional();
    }

    public List<ApiToken> findAllByOrderByCreatedAtDesc() {
        return client.sql("select " + COLUMNS + " from api_token order by created_at desc").query(MAPPER).list();
    }

    public void save(ApiToken token) {
        if (token.getId() == null) {
            KeyHolder keys = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "insert into api_token (name, token_hash, created_at, last_used_at) values (?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, token.getName());
                ps.setString(2, token.getTokenHash());
                ps.setLong(3, SqlTime.toMillis(token.getCreatedAt()));
                setNullableLong(ps, 4, SqlTime.toMillis(token.getLastUsedAt()));
                return ps;
            }, keys);
            Number key = keys.getKey();
            if (key != null) {
                token.setId(key.longValue());
            }
        } else {
            jdbc.update("update api_token set name = ?, token_hash = ?, created_at = ?, last_used_at = ? where id = ?",
                    token.getName(), token.getTokenHash(), SqlTime.toMillis(token.getCreatedAt()),
                    SqlTime.toMillis(token.getLastUsedAt()), token.getId());
        }
    }

    public void deleteById(long id) {
        client.sql("delete from api_token where id = :id").param("id", id).update();
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }
}
