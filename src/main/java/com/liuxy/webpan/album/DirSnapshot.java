package com.liuxy.webpan.album;

import java.time.LocalDateTime;

/**
 * 目录指纹投影：扫描开始时一次性载入某挂载的全部目录快照。
 *
 * @param id            media_dir_state 主键
 * @param relPath       目录相对路径
 * @param dirModified   上次采样的目录修改时间（毫秒精度）
 * @param entryCount    上次列出的条目数
 * @param childDirCount 上次列出的子目录数
 */
public record DirSnapshot(Long id, String relPath, LocalDateTime dirModified,
                          int entryCount, int childDirCount) {
}
