package com.liuxy.webpan.album;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 相册扫描出的单个媒体条目（图片/视频）。
 * 表结构与索引见 schema.sql（唯一索引由 MediaIndexMigration 维护）。
 */
@Getter
@Setter
@NoArgsConstructor
public class MediaItem {

    private Long id;

    private Long mountId;

    /** 相对挂载根目录的路径，以 / 开头 */
    private String relPath;

    /**
     * 所在目录的相对路径（挂载根为 "/"），用于按目录做增量比对。
     * 可空是为了兼容老库（由 MediaIndexMigration 回填），实际由扫描器保证非空。
     */
    private String parentPath;

    private String name;

    /** image / video */
    private String kind;

    private String mimeType;

    private long fileSize;

    private LocalDateTime fileModified;

    /** 拍摄时间；无 EXIF 时为文件修改时间 */
    private LocalDateTime takenAt;

    /** exif / video / mtime */
    private String takenSource;

    private Integer width;

    private Integer height;

    private Long durationMs;

    /**
     * EXIF 方向 1-8，空表示未记录或无 EXIF。
     * 扫描时已读一遍元数据，缩略图生成直接复用，不再二次解析 EXIF。
     */
    private Integer orientation;
}
