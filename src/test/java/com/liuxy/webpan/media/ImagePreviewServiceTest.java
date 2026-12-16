package com.liuxy.webpan.media;

import com.liuxy.webpan.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** 查看原图响应：ETag 必须是纯 ASCII（中文文件名曾导致 Tomcat 丢弃 ETag 头并刷 WARN） */
class ImagePreviewServiceTest {

    @TempDir
    Path dir;

    private final ImagePreviewService service = new ImagePreviewService(mock(ThumbnailService.class));

    @Test
    void etagIsAsciiForChineseFileName() throws Exception {
        Path file = dir.resolve("【哲风壁纸】AI拟人-DeepSeek拟人.jpg");
        Files.write(file, jpegStub(4));

        ResponseEntity<Resource> res = service.view(file, "/m/中文名.jpg", null);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().exists()).isTrue();
        String etag = res.getHeaders().getETag();
        assertThat(etag).isNotNull();
        assertThat(etag).matches("\"[0-9a-f]{32}\"");
        assertThat(etag.chars().allMatch(c -> c < 128)).as("ETag 必须全部是 ASCII 字符: %s", etag).isTrue();
    }

    @Test
    void ifNoneMatchReturnsNotModified() throws Exception {
        Path file = dir.resolve("photo.jpg");
        Files.write(file, jpegStub(4));

        String etag = service.view(file, "/m/photo.jpg", null).getHeaders().getETag();
        ResponseEntity<Resource> second = service.view(file, "/m/photo.jpg", etag);

        assertThat(etag).isNotNull();
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.NOT_MODIFIED);
        assertThat(second.getHeaders().getETag()).isEqualTo(etag);
    }

    @Test
    void etagChangesWhenFileIsReplaced() throws Exception {
        Path file = dir.resolve("photo.jpg");
        Files.write(file, jpegStub(4));
        String before = service.view(file, "/m/photo.jpg", null).getHeaders().getETag();

        Files.write(file, jpegStub(8));
        String after = service.view(file, "/m/photo.jpg", null).getHeaders().getETag();

        assertThat(before).isNotNull();
        assertThat(after).isNotNull().isNotEqualTo(before);
    }

    @Test
    void missingFileReturnsNotFound() {
        Path missing = dir.resolve("nope.jpg");
        assertThatThrownBy(() -> service.view(missing, "/m/nope.jpg", null))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    /** 最小 JPEG 头（0xFFD8FFE0），够 sniffMime 判成 image/jpeg 走原样输出 */
    private static byte[] jpegStub(int length) {
        byte[] bytes = new byte[length];
        bytes[0] = (byte) 0xFF;
        bytes[1] = (byte) 0xD8;
        bytes[2] = (byte) 0xFF;
        bytes[3] = (byte) 0xE0;
        return bytes;
    }
}
