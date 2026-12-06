package com.liuxy.webpan.media;

import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.config.WebpanProperties;
import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.mount.MountRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 缩略图缓存行为：宽度归一档位、失败负缓存与 TTL 到期重试。
 */
@SpringBootTest(properties = {
        "webpan.data-dir=./target/test-data",
        "webpan.album-auto-scan=false",
        "webpan.album-periodic-scan=false",
        "webpan.album-pregenerate-thumbnails=false"
})
class ThumbnailServiceTest {

    @TempDir
    Path root;

    @Autowired
    ThumbnailService thumbnails;
    @Autowired
    MountRepository mountRepository;
    @Autowired
    WebpanProperties props;

    String virtualRoot;
    Long mountId;

    @BeforeEach
    void createMount() throws IOException {
        Path cache = props.thumbnailsPath();
        if (Files.isDirectory(cache)) {
            try (Stream<Path> all = Files.walk(cache)) {
                for (Path p : all.sorted((a, b) -> b.getNameCount() - a.getNameCount()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
        Files.createDirectories(cache);
        Mount mount = new Mount();
        mount.setName("thumb-" + System.nanoTime());
        mount.setPhysicalPath(root.toString());
        mount.setVirtualPath("/ithumb-" + System.nanoTime());
        mount.setAlbumEnabled(true);
        mountRepository.save(mount);
        mountId = mount.getId();
        virtualRoot = mount.getVirtualPath();
    }

    @AfterEach
    void removeMount() {
        mountRepository.deleteById(mountId);
    }

    @Test
    void widthRequestsSnapToBuckets() throws Exception {
        writeJpeg("photo.jpg", 1200, 900);
        String vp = virtualRoot + "/photo.jpg";

        Path small = thumbnails.thumbnail(vp, 96);
        Path same = thumbnails.thumbnail(vp, 128);
        assertThat(same).as("96 与 128 归一到同一档位，不再各存一份").isEqualTo(small);

        Path medium = thumbnails.thumbnail(vp, 400);
        assertThat(medium).isNotEqualTo(small);
        BufferedImage image = ImageIO.read(medium.toFile());
        assertThat(image.getWidth()).isEqualTo(400);
        assertThat(image.getHeight()).as("降采样解码后比例仍需正确").isBetween(297, 303);

        Path large = thumbnails.thumbnail(vp, 1600);
        assertThat(ImageIO.read(large.toFile()).getWidth()).as("源图不足时不放大").isEqualTo(1200);
    }

    @Test
    void failureIsCachedAndRetriedAfterTtl() throws Exception {
        Files.write(root.resolve("broken.jpg"), new byte[]{1, 2, 3, 4, 5, 6, 7});
        String vp = virtualRoot + "/broken.jpg";

        assertThatThrownBy(() -> thumbnails.thumbnail(vp, 400)).isInstanceOf(ApiException.class);
        List<Path> markers = markers();
        assertThat(markers).hasSize(1);
        Path marker = markers.get(0);

        FileTime first = Files.getLastModifiedTime(marker);
        // TTL 内：直接拒绝，不重复解码（重复标记会被重写，mtime 不变即未重试）
        assertThatThrownBy(() -> thumbnails.thumbnail(vp, 400)).isInstanceOf(ApiException.class);
        assertThat(Files.getLastModifiedTime(marker)).isEqualTo(first);

        // 过期后允许再试一次
        Files.setLastModifiedTime(marker, FileTime.from(System.currentTimeMillis()
                - TimeUnit.HOURS.toMillis(7), TimeUnit.MILLISECONDS));
        assertThatThrownBy(() -> thumbnails.thumbnail(vp, 400)).isInstanceOf(ApiException.class);
        assertThat(Files.getLastModifiedTime(marker)).isNotEqualTo(first);
        assertThat(markers()).hasSize(1);
    }

    @Test
    void newFileVersionIsNotBlockedByOldMarker() throws Exception {
        Path file = root.resolve("later.jpg");
        Files.write(file, new byte[]{9, 9, 9});
        String vp = virtualRoot + "/later.jpg";
        assertThatThrownBy(() -> thumbnails.thumbnail(vp, 400)).isInstanceOf(ApiException.class);
        assertThat(markers()).hasSize(1);

        writeJpeg("later.jpg", 600, 600);
        // 同名但内容/大小已变，属于新版本：应正常生成，不受旧标记影响
        assertThat(Files.size(thumbnails.thumbnail(vp, 400))).isPositive();
    }

    @Test
    void knownOrientationIsUsedInsteadOfReParsingExif() throws Exception {
        // ImageIO 写出的 JPEG 不带 EXIF 方向，因此输出发生旋转只能来自传入的 knownOrientation
        writeJpeg("rot1.jpg", 600, 400);
        writeJpeg("rot6.jpg", 600, 400);

        BufferedImage straight = ImageIO.read(thumbnails.thumbnail(virtualRoot + "/rot1.jpg", 400, 1).toFile());
        assertThat(straight.getWidth()).isEqualTo(400);
        assertThat(straight.getHeight()).isLessThan(straight.getWidth());

        BufferedImage turned = ImageIO.read(thumbnails.thumbnail(virtualRoot + "/rot6.jpg", 400, 6).toFile());
        assertThat(turned.getHeight()).as("orientation=6 输出竖图").isGreaterThan(turned.getWidth());
    }

    private List<Path> markers() throws IOException {
        try (Stream<Path> all = Files.walk(props.thumbnailsPath())) {
            return all.filter(p -> p.getFileName().toString().endsWith(".fail")).toList();
        }
    }

    private void writeJpeg(String name, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y += 8) {
            for (int x = 0; x < width; x += 8) {
                image.setRGB(x, y, ((x * 7 + y * 13) & 0xFFFFFF) | 0xFF000000);
            }
        }
        Path file = root.resolve(name);
        if (!ImageIO.write(image, "jpg", file.toFile())) {
            throw new IOException("无法写出测试图片");
        }
    }
}
