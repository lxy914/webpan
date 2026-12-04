package com.liuxy.webpan.album;

import com.liuxy.webpan.config.WebpanProperties;
import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.mount.MountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 启动后自动扫描：仅针对启用相册、且从未扫描过的挂载。
 * 之后的变更通过界面手动触发重新扫描。
 */
@Component
public class AlbumAutoScan {

    private static final Logger log = LoggerFactory.getLogger(AlbumAutoScan.class);

    private final WebpanProperties props;
    private final MountRepository mountRepository;
    private final MediaScanner mediaScanner;

    public AlbumAutoScan(WebpanProperties props, MountRepository mountRepository, MediaScanner mediaScanner) {
        this.props = props;
        this.mountRepository = mountRepository;
        this.mediaScanner = mediaScanner;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!props.albumAutoScan()) {
            return;
        }
        for (Mount mount : mountRepository.findAll()) {
            if (mount.isAlbumEnabled() && mount.getLastScanAt() == null) {
                log.info("首次启动，自动扫描相册: {} ({})", mount.getName(), mount.getPhysicalPath());
                mediaScanner.scanAsync(mount.getId());
            }
        }
    }
}
