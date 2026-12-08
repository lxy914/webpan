package com.liuxy.webpan.album;

import java.time.LocalDateTime;

/**
 * 按目录增量比对所需的媒体条目最小投影，避免把整个 MediaItem 载入持久化上下文。
 *
 * @param id           media_item 主键，用于定向删除
 * @param name         文件名（目录内唯一，作为比对键）
 * @param fileSize     入库时的文件大小
 * @param fileModified 入库时的文件修改时间（毫秒精度）
 * @param takenAt      拍摄时间，历史遗留行可能为空需要补读元数据
 * @param takenSource  日期来源（exif / video / filename / mtime），用于判断文件名日期是否需要升级
 */
public record MediaIndexRow(Long id, String name, long fileSize,
                            LocalDateTime fileModified, LocalDateTime takenAt, String takenSource) {
}
