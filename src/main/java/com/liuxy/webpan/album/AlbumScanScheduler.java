package com.liuxy.webpan.album;

import com.liuxy.webpan.config.WebpanProperties;
import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.mount.MountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定时增量扫描：自动发现从外部复制进挂载目录的文件并入库。
 * 已入库且未变化的文件会被跳过，开销主要是目录遍历。
 */
@Component
public class AlbumScanScheduler {

    private static final Logger log = LoggerFactory.getLogger(AlbumScanScheduler.class);

    private final WebpanProperties props;
    private final MountRepository mountRepository;
    private final MediaScanner mediaScanner;

    public AlbumScanScheduler(WebpanProperties props, MountRepository mountRepository, MediaScanner mediaScanner) {
        this.props = props;
        this.mountRepository = mountRepository;
        this.mediaScanner = mediaScanner;
    }

    @Scheduled(fixedDelayString = "${webpan.album-scan-interval-ms:600000}", initialDelay = 120_000)
    public void periodicScan() {
        if (!props.albumPeriodicScan()) {
            return;
        }
        for (Mount mount : mountRepository.findAll()) {
            if (mount.isAlbumEnabled()) {
                boolean started = mediaScanner.scanAsync(mount.getId());
                if (started) {
                    log.debug("定时扫描: {}", mount.getName());
                }
            }
        }
    }
}
