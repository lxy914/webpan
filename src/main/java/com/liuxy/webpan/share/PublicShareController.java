package com.liuxy.webpan.share;

import com.liuxy.webpan.fs.FileResponses;
import com.liuxy.webpan.fs.MediaTypes;
import com.liuxy.webpan.media.ThumbnailService;
import com.liuxy.webpan.storage.VirtualPathResolver;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * 公开分享访问接口，不要求登录。
 */
@RestController
@RequestMapping("/api/public/shares")
public class PublicShareController {

    private final ShareService shareService;
    private final ThumbnailService thumbnailService;

    public PublicShareController(ShareService shareService, ThumbnailService thumbnailService) {
        this.shareService = shareService;
        this.thumbnailService = thumbnailService;
    }

    @GetMapping("/{token}")
    public ShareService.PublicShareInfo info(@PathVariable String token) {
        return shareService.info(shareService.requireValid(token));
    }

    @GetMapping("/{token}/list")
    public List<ShareService.PublicEntry> list(@PathVariable String token,
                                               @RequestParam(required = false) String path) {
        return shareService.listDirectory(shareService.requireValid(token), path);
    }

    @GetMapping("/{token}/content")
    public void content(@PathVariable String token,
                        @RequestParam(required = false) String path,
                        @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
                        HttpServletResponse response) {
        Share share = shareService.requireValid(token);
        VirtualPathResolver.Resolved resolved = shareService.resolveShareTarget(share, path);
        String mime = MediaTypes.mime(resolved.physical().getFileName().toString());
        FileResponses.write(resolved.physical(), mime, true, range, response);
    }

    @GetMapping("/{token}/download")
    public void download(@PathVariable String token,
                         @RequestParam(required = false) String path,
                         HttpServletResponse response) {
        Share share = shareService.requireValid(token);
        VirtualPathResolver.Resolved resolved = shareService.resolveShareTarget(share, path);
        shareService.increaseDownloadCount(share);
        String mime = MediaTypes.mime(resolved.physical().getFileName().toString());
        FileResponses.write(resolved.physical(), mime, false, null, response);
    }

    @GetMapping("/{token}/thumbnail")
    public ResponseEntity<Resource> thumbnail(@PathVariable String token,
                                              @RequestParam(required = false) String path,
                                              @RequestParam(defaultValue = "400") int w) {
        Share share = shareService.requireValid(token);
        VirtualPathResolver.Resolved resolved = shareService.resolveShareTarget(share, path);
        Path file = thumbnailService.thumbnail(
                toVirtualPath(share, resolved), w);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(7)).cachePrivate())
                .body(new FileSystemResource(file));
    }

    private String toVirtualPath(Share share, VirtualPathResolver.Resolved resolved) {
        if (!share.isDirectory()) {
            return share.getVirtualPath();
        }
        String rel = resolved.relPath();
        String mountBase = resolved.mount().getVirtualPath();
        // resolved.relPath 是相对挂载根的路径，拼出完整虚拟路径
        return mountBase + ("/".equals(rel) ? "" : rel);
    }
}
