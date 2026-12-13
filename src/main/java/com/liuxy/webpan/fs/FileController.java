package com.liuxy.webpan.fs;

import com.liuxy.webpan.media.ImagePreviewService;
import com.liuxy.webpan.media.ThumbnailService;
import com.liuxy.webpan.storage.VirtualPathResolver;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/fs")
public class FileController {

    private final FileService fileService;
    private final ThumbnailService thumbnailService;
    private final ImagePreviewService imagePreviewService;
    private final VirtualPathResolver resolver;

    public FileController(FileService fileService, ThumbnailService thumbnailService,
                          ImagePreviewService imagePreviewService, VirtualPathResolver resolver) {
        this.fileService = fileService;
        this.thumbnailService = thumbnailService;
        this.imagePreviewService = imagePreviewService;
        this.resolver = resolver;
    }

    public record MkdirRequest(String path, String name) {
    }

    public record RenameRequest(String path, String newName) {
    }

    public record MoveRequest(String path, String targetDir) {
    }

    @GetMapping("/list")
    public FileService.EntryList list(@RequestParam(defaultValue = "/") String path,
                                      @RequestParam(defaultValue = "false") boolean hidden,
                                      @RequestParam(defaultValue = "0") int offset,
                                      @RequestParam(defaultValue = "1000") int limit) {
        return fileService.list(path, hidden, offset, limit);
    }

    @GetMapping("/search")
    public List<FileService.FileEntry> search(@RequestParam String q,
                                              @RequestParam(required = false) Long mountId,
                                              @RequestParam(defaultValue = "200") int limit) {
        return fileService.search(q, mountId, limit);
    }

    @PostMapping("/upload")
    public Map<String, Object> upload(@RequestParam(defaultValue = "/") String path,
                                      @RequestParam("files") MultipartFile[] files) {
        return Map.of("uploaded", fileService.upload(path, files));
    }

    @PostMapping("/mkdir")
    public ResponseEntity<Void> mkdir(@RequestBody MkdirRequest request) {
        fileService.mkdir(request.path(), request.name());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/rename")
    public FileService.FileEntry rename(@RequestBody RenameRequest request) {
        return fileService.rename(request.path(), request.newName());
    }

    @PostMapping("/move")
    public ResponseEntity<Void> move(@RequestBody MoveRequest request) {
        fileService.move(request.path(), request.targetDir());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping
    public ResponseEntity<Void> delete(@RequestParam String path) {
        fileService.delete(path);
        return ResponseEntity.noContent().build();
    }

    /** 打包下载：单个目录或逗号分隔的多路径 */
    @GetMapping("/zip")
    public void zip(@RequestParam String paths, HttpServletResponse response) {
        List<String> pathList = Arrays.stream(paths.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        fileService.zip(pathList, response);
    }

    @GetMapping("/download")
    public void download(@RequestParam String path,
                         @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
                         HttpServletResponse response) {
        VirtualPathResolver.Resolved resolved = resolver.resolve(path);
        String mime = MediaTypes.mime(resolved.physical().getFileName().toString());
        FileResponses.write(resolved.physical(), mime, false, range, response);
    }

    @GetMapping("/content")
    public void content(@RequestParam String path,
                        @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
                        HttpServletResponse response) {
        VirtualPathResolver.Resolved resolved = resolver.resolve(path);
        String mime = MediaTypes.mime(resolved.physical().getFileName().toString());
        FileResponses.write(resolved.physical(), mime, true, range, response);
    }

    /**
     * 图片在线查看：按文件真实格式决定原样输出还是转成 JPEG，
     * 用于解决“扩展名骗人 / 浏览器不解 HEIC”导致点开原图空白。
     */
    @GetMapping("/view")
    public ResponseEntity<Resource> view(@RequestParam String path,
                                         @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false)
                                         String ifNoneMatch) {
        VirtualPathResolver.Resolved resolved = resolver.resolve(path);
        return imagePreviewService.view(resolved.physical(), path, ifNoneMatch);
    }

    @GetMapping("/subtitle")
    public ResponseEntity<byte[]> subtitle(@RequestParam String path) {
        return fileService.subtitle(path);
    }

    @GetMapping("/thumbnail")
    public ResponseEntity<Resource> thumbnail(@RequestParam String path,
                                              @RequestParam(defaultValue = "400") int w) {
        Path file = thumbnailService.thumbnail(path, w);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePrivate())
                .body(new FileSystemResource(file));
    }
}
