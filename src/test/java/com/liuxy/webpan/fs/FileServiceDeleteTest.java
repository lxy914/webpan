package com.liuxy.webpan.fs;

import com.liuxy.webpan.album.MediaItemRepository;
import com.liuxy.webpan.album.MediaScanner;
import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.mount.MountRepository;
import com.liuxy.webpan.storage.VirtualPathResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 删除接口：直接物理删除（无回收站），同时清理相册索引 */
class FileServiceDeleteTest {

    @TempDir
    Path root;

    private MediaItemRepository mediaItemRepository;
    private FileService fileService;

    @BeforeEach
    void setUp() {
        Mount mount = new Mount();
        mount.setId(1L);
        mount.setName("m");
        mount.setPhysicalPath(root.toString());
        mount.setVirtualPath("/m");
        mount.setAlbumEnabled(false);

        MountRepository mountRepository = mock(MountRepository.class);
        when(mountRepository.findAll()).thenReturn(List.of(mount));

        VirtualPathResolver resolver = new VirtualPathResolver(mountRepository);
        mediaItemRepository = mock(MediaItemRepository.class);
        fileService = new FileService(resolver, mediaItemRepository, mock(MediaScanner.class));
    }

    @Test
    void deleteRemovesDirectoryTreePhysically() throws Exception {
        Path dir = Files.createDirectories(root.resolve("album/2024"));
        Files.write(dir.resolve("a.jpg"), new byte[]{1, 2, 3});
        Files.write(root.resolve("album/cover.png"), new byte[]{4});

        fileService.delete("/m/album");

        assertThat(Files.exists(root.resolve("album"))).isFalse();
        assertThat(root.resolve("album/2024/a.jpg")).doesNotExist();
        verify(mediaItemRepository).deleteByPathOrChildren(1L, "/album", "/album/%");
    }

    @Test
    void deleteRemovesSingleFile() throws Exception {
        Path file = root.resolve("a.txt");
        Files.write(file, new byte[]{1});

        fileService.delete("/m/a.txt");

        assertThat(file).doesNotExist();
        verify(mediaItemRepository).deleteByPathOrChildren(1L, "/a.txt", "/a.txt/%");
    }

    @Test
    void deleteRejectsMountRoot() {
        assertThatThrownBy(() -> fileService.delete("/m"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void deleteMissingPathReturnsNotFound() {
        assertThatThrownBy(() -> fileService.delete("/m/nope"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
    }
}
