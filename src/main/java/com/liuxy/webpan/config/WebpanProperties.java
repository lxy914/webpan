package com.liuxy.webpan.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

@ConfigurationProperties(prefix = "webpan")
public record WebpanProperties(
        String dataDir,
        String authPassword,
        String ffmpegPath,
        boolean albumAutoScan
) {

    public WebpanProperties {
        if (dataDir == null || dataDir.isBlank()) {
            dataDir = "./data";
        }
        if (authPassword == null || authPassword.isBlank()) {
            authPassword = "admin";
        }
        if (ffmpegPath == null) {
            ffmpegPath = "";
        }
    }

    public Path dataPath() {
        return Path.of(dataDir).toAbsolutePath().normalize();
    }
}
