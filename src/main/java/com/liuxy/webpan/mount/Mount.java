package com.liuxy.webpan.mount;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 挂载点：把服务器上的任意物理目录映射为网盘中的一个虚拟目录。
 */
@Getter
@Setter
@NoArgsConstructor
public class Mount {

    private Long id;

    private String name;

    /** 服务器物理目录绝对路径 */
    private String physicalPath;

    /** 对外虚拟路径，如 /photos，不带结尾斜杠 */
    private String virtualPath;

    /** 是否参与相册扫描 */
    private boolean albumEnabled = true;

    private int sortOrder = 0;

    private LocalDateTime lastScanAt;

    /** 上次忽略目录指纹、逐目录重新比对的时间（周期性全量核对） */
    private LocalDateTime lastFullSweepAt;

    private LocalDateTime createdAt = LocalDateTime.now();
}
