package com.liuxy.webpan.upload;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 分块上传会话：分块文件存放在 data/uploads/{id}/ 下，支持断点续传。
 */
@Getter
@Setter
@NoArgsConstructor
public class UploadSession {

    private String id;

    private String dirVirtualPath;

    private String fileName;

    private long fileSize;

    private long chunkSize;

    private int totalChunks;

    private LocalDateTime createdAt = LocalDateTime.now();

    /** 客户端文件修改时间（epoch 毫秒），落盘后应用到目标文件，保证无 EXIF 照片的时间线正确 */
    private Long mtime;
}
