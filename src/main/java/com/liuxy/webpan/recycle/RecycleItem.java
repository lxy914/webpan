package com.liuxy.webpan.recycle;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 回收站条目：删除的文件/目录被移入 data/recycle 下，保留原始位置信息以便还原。
 */
@Getter
@Setter
@NoArgsConstructor
public class RecycleItem {

    private Long id;

    private Long mountId;

    /** 删除时相对挂载根的路径，如 /2024/a.jpg */
    private String relPath;

    private String name;

    private boolean directory;

    private long size;

    private LocalDateTime deletedAt;

    /** 回收站目录内的相对路径：{uuid}/{name} */
    private String recyclePath;
}
