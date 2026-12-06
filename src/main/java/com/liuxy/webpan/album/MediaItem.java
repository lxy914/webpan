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
        @Index(name = "idx_media_mount_parent", columnList = "mount_id, parent_path"),
        @Index(name = "idx_media_taken", columnList = "taken_at, id")
})
// 注：(mount_id, rel_path) 的唯一索引由 MediaIndexMigration 用 SQL 建立，
// 因为 ddl-auto=update 不会为已存在的表发出 unique 索引 DDL。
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

    /**
     * 所在目录的相对路径（挂载根为 "/"），用于按目录做增量比对。
     * 声明为可空是为了让 Hibernate 能在已有数据的 SQLite 表上 alter table 追加该列，
     * 实际由扫描器与首次启动的回填保证非空。
     */
    @Column(name = "parent_path", length = 1024)
    private String parentPath;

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

    /**
     * EXIF 方向 1-8，空表示未记录或无 EXIF。
     * 扫描时已读一遍元数据，缩略图生成直接复用，不再二次解析 EXIF。
     */
    @Column(name = "orientation")
    private Integer orientation;
}
