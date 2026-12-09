package com.liuxy.webpan;

import com.liuxy.webpan.config.ImageIoRuntimeHints;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

@SpringBootApplication
@EnableScheduling
@ImportRuntimeHints(ImageIoRuntimeHints.class)
public class WebpanApplication {

    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(WebpanApplication.class);
        // 必须在 DataSource 初始化前创建数据目录，否则 SQLite 无法打开数据库文件
        app.addInitializers((ApplicationContextInitializer<org.springframework.context.ConfigurableApplicationContext>) ctx -> {
            String dataDir = ctx.getEnvironment().getProperty("webpan.data-dir");
            if (dataDir == null || dataDir.isBlank()) {
                dataDir = Path.of(System.getProperty("user.home"), ".webpan").toString();
            }
            try {
                Files.createDirectories(Path.of(dataDir).toAbsolutePath().normalize());
            } catch (IOException e) {
                throw new UncheckedIOException("无法创建数据目录: " + dataDir, e);
            }
        });
        app.run(args);
    }

}
