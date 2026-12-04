package com.liuxy.webpan.album;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 相册扫描出的单个媒体条目（图片/视频）。
 */
@Entity
@Table(name = "media_item", indexes = {
        @Index(name = "idx_media_mount_rel", columnList = "mount_id, rel_path", unique = true),
        @Index(name = "idx_media_taken", columnList = "taken_at, id")
})
@Getter
@Setter
@NoArgsConstructor
public class MediaItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "mount_id", nullable = false)
    private Long mountId;

    /** 相对挂载根目录的路径，以 / 开头 */
    @Column(name = "rel_path", nullable = false, length = 1024)
    private String relPath;

    @Column(nullable = false, length = 512)
    private String name;

    /** image / video */
    @Column(nullable = false, length = 16)
    private String kind;

    @Column(name = "mime_type", length = 128)
    private String mimeType;

    @Column(name = "file_size", nullable = false)
    private long fileSize;

    @Column(name = "file_modified")
    private LocalDateTime fileModified;

    /** 拍摄时间；无 EXIF 时为文件修改时间 */
    @Column(name = "taken_at", nullable = false)
    private LocalDateTime takenAt;

    /** exif / video / mtime */
    @Column(name = "taken_source", length = 16)
    private String takenSource;

    private Integer width;

    private Integer height;

    @Column(name = "duration_ms")
    private Long durationMs;

    /** 最近一次扫描的批次号，用于清理已删除文件 */
    @Column(name = "scan_run", length = 64)
    private String scanRun;
}
