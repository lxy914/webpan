package com.liuxy.webpan.album;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 目录扫描指纹：记录上次实际列出某个目录时的目录自身修改时间与条目数。
 * <p>
 * 扫描时先比较目录自身的 mtime（列出目录条目即可得到，无需额外 stat）：若与快照一致
 * 且该目录上次不含子目录，则整目录跳过（既不列目录也不比对文件），把每轮开销从
 * O(全部媒体文件) 降到 O(发生变更的目录)。含子目录的目录仍会列出以便继续下钻，
 * 但 mtime 与条目数一致时跳过其中的文件比对。
 */
@Entity
@Table(name = "media_dir_state")
// 索引由 MediaIndexMigration 建立（(mount_id, rel_path) 唯一）
@Getter
@Setter
@NoArgsConstructor
public class MediaDirState {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "mount_id", nullable = false)
    private Long mountId;

    /** 目录相对挂载根的路径，以 / 开头，挂载根为 "/" */
    @Column(name = "rel_path", nullable = false, length = 1024)
    private String relPath;

    /** 上次列出目录之前采样到的目录自身修改时间（毫秒精度） */
    @Column(name = "dir_modified", nullable = false)
    private LocalDateTime dirModified;

    /** 上次列出的条目总数（文件 + 子目录，不含隐藏项判断） */
    @Column(name = "entry_count", nullable = false)
    private int entryCount;

    /** 上次列出的子目录数；仅当为 0 时才允许整目录跳过（子目录内的变更不会冒泡到父目录 mtime） */
    @Column(name = "child_dir_count", nullable = false)
    private int childDirCount;

    /** 上次实际列出该目录的时间 */
    @Column(name = "checked_at", nullable = false)
    private LocalDateTime checkedAt;
}
