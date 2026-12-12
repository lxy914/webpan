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

    /** exif / exif0 / xmp / video / ffprobe / filename / mtime */
    private String takenSource;

    private Integer width;

    private Integer height;

    private Long durationMs;

    /**
     * EXIF 方向 1-8（取自 IFD0），空表示未记录或无 EXIF。
     * 缩略图统一交给 ffmpeg 自动转正，此值仅作存档与诊断。
     */
    private Integer orientation;

    /**
     * 写入 {@code takenAt} 时使用的解析规则版本（见 MediaMetadataReader.READER_VERSION）。
     * 低于当前版本的行会在下一轮比对时重读一次，使新增规则对存量条目生效。
     */
    private Integer metaVersion;
}
