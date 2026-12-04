package com.liuxy.webpan.playback;

import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.storage.VirtualPathResolver;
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
        PlaybackProgress progress = repository.findByVirtualPath(virtualPath).orElseGet(() -> {
            PlaybackProgress created = new PlaybackProgress();
            created.setVirtualPath(virtualPath);
            return created;
        });
        progress.setPositionMs(Math.max(0, request.positionMs()));
        progress.setDurationMs(request.durationMs());
        progress.setUpdatedAt(LocalDateTime.now());
        repository.save(progress);
        return ResponseEntity.noContent().build();
    }
}
