package com.liuxy.webpan.playback;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 音视频播放进度，按虚拟路径记录，支持跨浏览器/设备续播。
 */
@Getter
@Setter
@NoArgsConstructor
public class PlaybackProgress {

    private Long id;

    private String virtualPath;

    private long positionMs;

    private Long durationMs;

    private LocalDateTime updatedAt;
}
