package com.liuxy.webpan.upload;

import com.liuxy.webpan.common.SqlTime;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class UploadSessionRepository {

    private static final String COLUMNS =
            "id, dir_virtual_path, file_name, file_size, chunk_size, total_chunks, created_at, mtime";

    private static final RowMapper<UploadSession> MAPPER = (rs, n) -> {
        UploadSession session = new UploadSession();
        session.setId(rs.getString("id"));
        session.setDirVirtualPath(rs.getString("dir_virtual_path"));
        session.setFileName(rs.getString("file_name"));
        session.setFileSize(rs.getLong("file_size"));
        session.setChunkSize(rs.getLong("chunk_size"));
        session.setTotalChunks(rs.getInt("total_chunks"));
        session.setCreatedAt(SqlTime.getNullable(rs, "created_at"));
        long mtime = rs.getLong("mtime");
        session.setMtime(rs.wasNull() ? null : mtime);
        return session;
    };

    private final JdbcClient client;

    public UploadSessionRepository(JdbcClient client) {
        this.client = client;
    }

    public Optional<UploadSession> findById(String id) {
        return client.sql("select " + COLUMNS + " from upload_session where id = :id")
                .param("id", id).query(MAPPER).optional();
    }

    public Optional<UploadSession> findFirstByDirVirtualPathAndFileNameAndFileSizeAndCreatedAtAfterOrderByCreatedAtDesc(
            String dirVirtualPath, String fileName, long fileSize, LocalDateTime after) {
        return client.sql("select " + COLUMNS + " from upload_session "
                        + "where dir_virtual_path = :dir and file_name = :name and file_size = :size "
                        + "and created_at > :after order by created_at desc limit 1")
                .param("dir", dirVirtualPath).param("name", fileName)
                .param("size", fileSize).param("after", SqlTime.toMillis(after))
                .query(MAPPER).optional();
    }

    public List<UploadSession> findByCreatedAtBefore(LocalDateTime time) {
        return client.sql("select " + COLUMNS + " from upload_session where created_at < :t")
                .param("t", SqlTime.toMillis(time)).query(MAPPER).list();
    }

    /** 会话以客户端生成的 UUID 为主键，存在则整体覆盖（幂等） */
    public void save(UploadSession session) {
        client.sql("insert into upload_session (id, dir_virtual_path, file_name, file_size, chunk_size, "
                        + "total_chunks, created_at, mtime) values (:id, :dir, :name, :size, :chunk, :total, :created, :mtime) "
                        + "on conflict(id) do update set dir_virtual_path = excluded.dir_virtual_path, "
                        + "file_name = excluded.file_name, file_size = excluded.file_size, "
                        + "chunk_size = excluded.chunk_size, total_chunks = excluded.total_chunks, "
                        + "created_at = excluded.created_at, mtime = excluded.mtime")
                .param("id", session.getId())
                .param("dir", session.getDirVirtualPath())
                .param("name", session.getFileName())
                .param("size", session.getFileSize())
                .param("chunk", session.getChunkSize())
                .param("total", session.getTotalChunks())
                .param("created", SqlTime.toMillis(session.getCreatedAt()))
                .param("mtime", session.getMtime())
                .update();
    }

    public void delete(UploadSession session) {
        if (session.getId() != null) {
            client.sql("delete from upload_session where id = :id").param("id", session.getId()).update();
        }
    }
}
