package com.liuxy.webpan.recycle;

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
 * 回收站条目：删除的文件/目录被移入 data/recycle 下，保留原始位置信息以便还原。
 */
@Entity
@Table(name = "recycle_item", indexes = {
        @Index(name = "idx_recycle_deleted", columnList = "deleted_at")
})
@Getter
@Setter
@NoArgsConstructor
public class RecycleItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "mount_id", nullable = false)
    private Long mountId;

    /** 删除时相对挂载根的路径，如 /2024/a.jpg */
    @Column(name = "rel_path", nullable = false, length = 1024)
    private String relPath;

    @Column(nullable = false, length = 512)
    private String name;

    @Column(nullable = false)
    private boolean directory;

    @Column(nullable = false)
    private long size;

    @Column(name = "deleted_at", nullable = false)
    private LocalDateTime deletedAt;

    /** 回收站目录内的相对路径：{uuid}/{name} */
    @Column(name = "recycle_path", nullable = false, length = 512)
    private String recyclePath;
}
