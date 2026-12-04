package com.liuxy.webpan.share;

import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.fs.MediaTypes;
import com.liuxy.webpan.storage.VirtualPathResolver;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

@Service
public class ShareService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final ShareRepository shareRepository;
    private final VirtualPathResolver resolver;

    public ShareService(ShareRepository shareRepository, VirtualPathResolver resolver) {
        this.shareRepository = shareRepository;
        this.resolver = resolver;
    }

    public record CreateRequest(String path, Integer expiresInHours, String accessCode) {
    }

    public record ShareDto(Long id, String token, String virtualPath, String fileName, boolean directory,
                           LocalDateTime createdAt, LocalDateTime expiresAt, long downloadCount, boolean hasCode) {
    }

    public record PublicEntry(String name, String relativePath, boolean directory, long size,
                              String kind, LocalDateTime modified) {
    }

    public List<ShareDto> list() {
        return shareRepository.findAllByOrderByCreatedAtDesc().stream().map(this::toDto).toList();
    }

    public ShareDto create(CreateRequest request) {
        String vp = VirtualPathResolver.normalize(request.path());
        if ("/".equals(vp)) {
            throw ApiException.badRequest("不能分享根目录");
        }
        VirtualPathResolver.Resolved resolved = resolver.resolve(vp);
        Path physical = resolved.physical();
        if (!Files.exists(physical)) {
            throw ApiException.notFound("分享的路径不存在");
        }
        Share share = new Share();
        share.setToken(newToken());
        share.setVirtualPath(vp);
        share.setFileName(physical.getFileName().toString());
        share.setDirectory(Files.isDirectory(physical));
        if (request.expiresInHours() != null && request.expiresInHours() > 0) {
            share.setExpiresAt(LocalDateTime.now().plusHours(request.expiresInHours()));
        }
        String code = request.accessCode() == null ? "" : request.accessCode().trim();
        if (!code.isEmpty()) {
            if (code.length() > 20) {
                throw ApiException.badRequest("提取码过长（最多 20 个字符）");
            }
            share.setAccessCode(code);
        }
        shareRepository.save(share);
        return toDto(share);
    }

    public void delete(long id) {
        shareRepository.deleteById(id);
    }

    public Share requireValid(String token) {
        Share share = shareRepository.findByToken(token)
                .orElseThrow(() -> ApiException.notFound("分享不存在或已取消"));
        if (share.getExpiresAt() != null && share.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new ApiException(HttpStatus.GONE, "分享已过期");
        }
        return share;
    }

    /** 校验提取码（分享无密码时直接通过） */
    public void verifyCode(Share share, String code) {
        String expected = share.getAccessCode();
        if (expected == null || expected.isBlank()) {
            return;
        }
        String actual = code == null ? "" : code;
        if (!MessageDigest.isEqual(actual.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "提取码错误");
        }
    }

    /** 把分享内的相对路径解析为物理路径，并校验不越出分享目录 */
    public VirtualPathResolver.Resolved resolveShareTarget(Share share, String relativePath) {
        if (!share.isDirectory()) {
            return resolver.resolve(share.getVirtualPath());
        }
        String rel = relativePath == null ? "" : relativePath.trim().replace('\\', '/');
        while (rel.startsWith("/")) {
            rel = rel.substring(1);
        }
        if (rel.contains("..")) {
            throw ApiException.badRequest("非法路径");
        }
        String target = rel.isEmpty() ? share.getVirtualPath() : share.getVirtualPath() + "/" + rel;
        VirtualPathResolver.Resolved resolved = resolver.resolve(target);
        VirtualPathResolver.Resolved root = resolver.resolve(share.getVirtualPath());
        if (!resolved.physical().toAbsolutePath().normalize()
                .startsWith(root.physical().toAbsolutePath().normalize())) {
            throw ApiException.forbidden("非法路径");
        }
        return resolved;
    }

    public List<PublicEntry> listDirectory(Share share, String relativePath) {
        VirtualPathResolver.Resolved resolved = resolveShareTarget(share, relativePath);
        if (!Files.isDirectory(resolved.physical())) {
            throw ApiException.badRequest("不是目录");
        }
        String baseRaw = relativePath == null ? "" : relativePath.trim().replace('\\', '/');
        while (baseRaw.startsWith("/")) {
            baseRaw = baseRaw.substring(1);
        }
        while (baseRaw.endsWith("/")) {
            baseRaw = baseRaw.substring(0, baseRaw.length() - 1);
        }
        final String base = baseRaw;
        List<PublicEntry> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.list(resolved.physical())) {
            stream.filter(p -> !p.getFileName().toString().startsWith(".")).forEach(p -> {
                String name = p.getFileName().toString();
                try {
                    boolean directory = Files.isDirectory(p);
                    long size = directory ? 0 : Files.size(p);
                    String rel = base.isEmpty() ? name : base + "/" + name;
                    entries.add(new PublicEntry(name, rel, directory, size,
                            directory ? null : MediaTypes.kind(name),
                            LocalDateTime.ofInstant(Files.getLastModifiedTime(p).toInstant(),
                                    java.time.ZoneId.systemDefault())));
                } catch (IOException ignored) {
                    // 跳过不可读条目
                }
            });
        } catch (IOException e) {
            throw ApiException.notFound("目录不可读");
        }
        entries.sort(Comparator.comparing(PublicEntry::directory, Comparator.reverseOrder())
                .thenComparing(PublicEntry::name, String.CASE_INSENSITIVE_ORDER));
        return entries;
    }

    public record PublicShareInfo(String fileName, boolean directory, Long size, String kind, String mimeType,
                                  LocalDateTime expiresAt, boolean needsCode) {
    }

    public PublicShareInfo info(Share share) {
        Path physical = resolver.resolve(share.getVirtualPath()).physical();
        try {
            boolean directory = Files.isDirectory(physical);
            long size = directory ? 0 : Files.size(physical);
            String kind = directory ? null : MediaTypes.kind(share.getFileName());
            boolean needsCode = share.getAccessCode() != null && !share.getAccessCode().isBlank();
            return new PublicShareInfo(share.getFileName(), directory, size, kind,
                    directory ? null : MediaTypes.mime(share.getFileName()), share.getExpiresAt(), needsCode);
        } catch (IOException e) {
            throw ApiException.notFound("分享的文件已不存在");
        }
    }

    public void increaseDownloadCount(Share share) {
        share.setDownloadCount(share.getDownloadCount() + 1);
        shareRepository.save(share);
    }

    private ShareDto toDto(Share share) {
        return new ShareDto(share.getId(), share.getToken(), share.getVirtualPath(), share.getFileName(),
                share.isDirectory(), share.getCreatedAt(), share.getExpiresAt(), share.getDownloadCount(),
                share.getAccessCode() != null && !share.getAccessCode().isBlank());
    }

    private static String newToken() {
        byte[] bytes = new byte[12];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
