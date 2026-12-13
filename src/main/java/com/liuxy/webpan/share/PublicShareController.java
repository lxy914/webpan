package com.liuxy.webpan.share;

import com.liuxy.webpan.fs.FileResponses;
import com.liuxy.webpan.fs.FileService;
import com.liuxy.webpan.fs.MediaTypes;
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
 * 设置了提取码的分享需要在请求中携带 code 参数（缩略图/预览等 img 标签也能传参）。
 */
@RestController
@RequestMapping("/api/public/shares")
public class PublicShareController {

    private final ShareService shareService;
    private final ThumbnailService thumbnailService;
    private final FileService fileService;
    private final ImagePreviewService imagePreviewService;

    public PublicShareController(ShareService shareService, ThumbnailService thumbnailService,
                                 FileService fileService, ImagePreviewService imagePreviewService) {
        this.shareService = shareService;
        this.thumbnailService = thumbnailService;
        this.fileService = fileService;
        this.imagePreviewService = imagePreviewService;
    }

    /**
     * 分享信息。不带 code 时正常返回（needsCode 告知前端需要提取码）；
     * 带 code 时额外校验，错误返回 401，供前端验证提取码是否正确。
     */
    @GetMapping("/{token}")
    public ShareService.PublicShareInfo info(@PathVariable String token,
                                             @RequestParam(required = false) String code) {
        Share share = shareService.requireValid(token);
        if (code != null && !code.isEmpty()) {
            shareService.verifyCode(share, code);
        }
        return shareService.info(share);
    }

    @GetMapping("/{token}/list")
    public List<ShareService.PublicEntry> list(@PathVariable String token,
                                               @RequestParam(required = false) String path,
                                               @RequestParam(required = false) String code) {
        Share share = shareService.requireValid(token);
        shareService.verifyCode(share, code);
        return shareService.listDirectory(share, path);
    }

    @GetMapping("/{token}/content")
    public void content(@PathVariable String token,
                        @RequestParam(required = false) String path,
                        @RequestParam(required = false) String code,
                        @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
                        HttpServletResponse response) {
        Share share = shareService.requireValid(token);
        shareService.verifyCode(share, code);
        VirtualPathResolver.Resolved resolved = shareService.resolveShareTarget(share, path);
        String mime = MediaTypes.mime(resolved.physical().getFileName().toString());
        FileResponses.write(resolved.physical(), mime, true, range, response);
    }

    @GetMapping("/{token}/download")
    public void download(@PathVariable String token,
                         @RequestParam(required = false) String path,
                         @RequestParam(required = false) String code,
                         HttpServletResponse response) {
        Share share = shareService.requireValid(token);
        shareService.verifyCode(share, code);
        VirtualPathResolver.Resolved resolved = shareService.resolveShareTarget(share, path);
        shareService.increaseDownloadCount(share);
        String mime = MediaTypes.mime(resolved.physical().getFileName().toString());
        FileResponses.write(resolved.physical(), mime, false, null, response);
    }

    @GetMapping("/{token}/zip")
    public void zip(@PathVariable String token,
                    @RequestParam(required = false) String path,
                    @RequestParam(required = false) String code,
                    HttpServletResponse response) {
        Share share = shareService.requireValid(token);
        shareService.verifyCode(share, code);
        VirtualPathResolver.Resolved resolved = shareService.resolveShareTarget(share, path);
        String vp = resolved.mount().getVirtualPath() + ("/".equals(resolved.relPath()) ? "" : resolved.relPath());
        fileService.zip(List.of(vp), response);
    }

    @GetMapping("/{token}/thumbnail")
    public ResponseEntity<Resource> thumbnail(@PathVariable String token,
                                              @RequestParam(required = false) String path,
                                              @RequestParam(required = false) String code,
                                              @RequestParam(defaultValue = "400") int w) {
        Share share = shareService.requireValid(token);
        shareService.verifyCode(share, code);
        VirtualPathResolver.Resolved resolved = shareService.resolveShareTarget(share, path);
        Path file = thumbnailService.thumbnail(toVirtualPath(share, resolved), w);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(7)).cachePrivate())
                .body(new FileSystemResource(file));
    }

    /** 图片在线查看，与 /api/fs/view 同逻辑（浏览器解不了的格式走转码） */
    @GetMapping("/{token}/view")
    public ResponseEntity<Resource> view(@PathVariable String token,
                                        @RequestParam(required = false) String path,
                                        @RequestParam(required = false) String code,
                                        @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false)
                                        String ifNoneMatch) {
        Share share = shareService.requireValid(token);
        shareService.verifyCode(share, code);
        VirtualPathResolver.Resolved resolved = shareService.resolveShareTarget(share, path);
        return imagePreviewService.view(resolved.physical(), toVirtualPath(share, resolved), ifNoneMatch);
    }

    private String toVirtualPath(Share share, VirtualPathResolver.Resolved resolved) {
        if (!share.isDirectory()) {
            return share.getVirtualPath();
        }
        String rel = resolved.relPath();
        String mountBase = resolved.mount().getVirtualPath();
        return mountBase + ("/".equals(rel) ? "" : rel);
    }
}
