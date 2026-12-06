package com.liuxy.webpan;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

// 使用独立的数据目录，避免测试污染真实的 ~/.webpan 数据
@SpringBootTest(properties = {
        "webpan.data-dir=./target/test-data",
        "webpan.album-auto-scan=false",
        "webpan.album-periodic-scan=false",
        "webpan.album-watch=false"
})
class WebpanApplicationTests {

    static {
        // @SpringBootTest 不会执行 main 中的 ApplicationContextInitializer，需要提前创建数据目录
        try {
            Files.createDirectories(Path.of("./target/test-data").toAbsolutePath().normalize());
        } catch (IOException e) {
            throw new UncheckedIOException("无法创建测试数据目录", e);
        }
    }

    @Test
    void contextLoads() {
    }
}
