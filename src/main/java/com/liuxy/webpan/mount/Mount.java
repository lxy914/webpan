package com.liuxy.webpan.mount;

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
 * 挂载点：把服务器上的任意物理目录映射为网盘中的一个虚拟目录。
 */
@Entity
@Table(name = "mount")
@Getter
@Setter
@NoArgsConstructor
public class Mount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 128)
    private String name;

    /** 服务器物理目录绝对路径 */
    @Column(name = "physical_path", nullable = false, length = 1024)
    private String physicalPath;

    /** 对外虚拟路径，如 /photos，不带结尾斜杠 */
    @Column(name = "virtual_path", nullable = false, unique = true, length = 512)
    private String virtualPath;

    /** 是否参与相册扫描 */
    @Column(name = "album_enabled", nullable = false)
    private boolean albumEnabled = true;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder = 0;

    @Column(name = "last_scan_at")
    private LocalDateTime lastScanAt;

    /** 上次忽略目录指纹、逐目录重新比对的时间（周期性全量核对） */
    @Column(name = "last_full_sweep_at")
    private LocalDateTime lastFullSweepAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
