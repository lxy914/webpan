package com.liuxy.webpan.playback;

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
 * 音视频播放进度，按虚拟路径记录，支持跨浏览器/设备续播。
 */
@Entity
@Table(name = "playback_progress", indexes = {
        @Index(name = "idx_playback_path", columnList = "virtual_path", unique = true)
})
@Getter
@Setter
@NoArgsConstructor
public class PlaybackProgress {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "virtual_path", nullable = false, length = 1024)
    private String virtualPath;

    @Column(name = "position_ms", nullable = false)
    private long positionMs;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
