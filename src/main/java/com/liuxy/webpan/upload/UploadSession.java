package com.liuxy.webpan.upload;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 分块上传会话：分块文件存放在 data/uploads/{id}/ 下，支持断点续传。
 */
@Entity
@Table(name = "upload_session", indexes = {
        @Index(name = "idx_upload_lookup", columnList = "dir_virtual_path, file_name, file_size")
})
@Getter
@Setter
@NoArgsConstructor
public class UploadSession {

    @Id
    @Column(length = 32)
    private String id;

    @Column(name = "dir_virtual_path", nullable = false, length = 1024)
    private String dirVirtualPath;

    @Column(name = "file_name", nullable = false, length = 512)
    private String fileName;

    @Column(name = "file_size", nullable = false)
    private long fileSize;

    @Column(name = "chunk_size", nullable = false)
    private long chunkSize;

    @Column(name = "total_chunks", nullable = false)
    private int totalChunks;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    /** 客户端文件修改时间（epoch 毫秒），落盘后应用到目标文件，保证无 EXIF 照片的时间线正确 */
    @Column(name = "mtime")
    private Long mtime;
}
