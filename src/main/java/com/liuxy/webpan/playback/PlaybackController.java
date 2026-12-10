package com.liuxy.webpan.playback;

import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.storage.VirtualPathResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/**
 * 音视频播放进度的读写接口，供查看器跨设备续播。
 */
@RestController
@RequestMapping("/api/playback")
public class PlaybackController {

    private static final Logger log = LoggerFactory.getLogger(PlaybackController.class);

    private final PlaybackProgressRepository repository;

    public PlaybackController(PlaybackProgressRepository repository) {
        this.repository = repository;
    }

    public record SaveRequest(String path, long positionMs, Long durationMs) {
    }

    public record ProgressDto(String path, long positionMs, Long durationMs, LocalDateTime updatedAt) {
    }

    @GetMapping
    public ResponseEntity<ProgressDto> get(@RequestParam String path) {
        String virtualPath = VirtualPathResolver.normalize(path);
        return repository.findByVirtualPath(virtualPath)
                .map(progress -> ResponseEntity.ok(new ProgressDto(virtualPath, progress.getPositionMs(),
                        progress.getDurationMs(), progress.getUpdatedAt())))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping
    @Transactional
    public ResponseEntity<Void> save(@RequestBody SaveRequest request) {
        if (request.path() == null || request.path().isBlank()) {
            throw ApiException.badRequest("path 不能为空");
        }
        String virtualPath = VirtualPathResolver.normalize(request.path());
        try {
            PlaybackProgress progress = repository.findByVirtualPath(virtualPath).orElseGet(() -> {
                PlaybackProgress created = new PlaybackProgress();
                created.setVirtualPath(virtualPath);
                return created;
            });
            progress.setPositionMs(Math.max(0, request.positionMs()));
            progress.setDurationMs(request.durationMs());
            progress.setUpdatedAt(LocalDateTime.now());
            repository.save(progress);
        } catch (DataAccessException e) {
            // 进度上报是尽力而为：库繁忙/锁定时丢弃本次（前端约 4s 后还会再报），
            // 不让一次写失败把播放体验变成 500 弹错
            log.debug("播放进度保存失败（忽略本次）: {}", e.getMessage());
        }
        return ResponseEntity.noContent().build();
    }
}
