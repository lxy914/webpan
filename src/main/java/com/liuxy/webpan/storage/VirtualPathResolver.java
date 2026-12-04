package com.liuxy.webpan.storage;

import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.mount.MountRepository;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * 虚拟路径 -> 物理路径解析。
 * <p>
 * 规则：虚拟路径以 "/" 开头；挂载点按最长前缀匹配；解析结果必须落在挂载根目录之内，
 * 同时拒绝通过符号链接逃逸到挂载目录之外。
 */
@Component
public class VirtualPathResolver {

    private final MountRepository mountRepository;

    public VirtualPathResolver(MountRepository mountRepository) {
        this.mountRepository = mountRepository;
    }

    /**
     * 虚拟路径的解析结果。
     *
     * @param mount    命中的挂载点（按最长前缀匹配），提供挂载根目录、挂载 ID 等元信息
     * @param physical 对应的物理路径 = 挂载根目录 + 相对路径，已 normalize，且通过越界与符号链接校验
     * @param relPath  相对于挂载根目录的路径，以 "/" 开头；命中挂载根目录本身时为 "/"
     */
    public record Resolved(Mount mount, Path physical, String relPath) {
    }

    public Resolved resolve(String virtualPath) {
        String vp = normalize(virtualPath);
        Mount best = null;
        for (Mount m : mountRepository.findAll()) {
            String mp = m.getVirtualPath();
            if (vp.equals(mp) || vp.startsWith(mp + "/")) {
                if (best == null || mp.length() > best.getVirtualPath().length()) {
                    best = m;
                }
            }
        }
        if (best == null) {
            throw ApiException.notFound("路径不存在: " + vp);
        }
        String rel = vp.substring(best.getVirtualPath().length());
        if (rel.isEmpty()) {
            rel = "/";
        }
        Path root = toRoot(best);
        Path target = rel.equals("/") ? root : root.resolve(rel.substring(1)).normalize();
        assertInside(root, target);
        return new Resolved(best, target, rel);
    }

    public Path toRoot(Mount mount) {
        return Path.of(mount.getPhysicalPath()).toAbsolutePath().normalize();
    }

    /** 校验物理路径没有越出挂载根目录（含符号链接检查） */
    public void assertInside(Path root, Path target) {
        if (!target.startsWith(root)) {
            throw ApiException.badRequest("非法路径");
        }
        try {
            if (Files.exists(target)) {
                Path realRoot = Files.exists(root) ? root.toRealPath() : root;
                Path realTarget = target.toRealPath();
                if (!realTarget.startsWith(realRoot)) {
                    throw ApiException.forbidden("非法路径：超出挂载目录范围");
                }
            }
        } catch (IOException e) {
            throw ApiException.notFound("路径不可访问");
        }
    }

    /**
     * 规范化虚拟路径：统一分隔符、去掉 "."、拒绝 ".."、去掉结尾斜杠。
     */
    public static String normalize(String virtualPath) {
        if (virtualPath == null || virtualPath.isBlank()) {
            return "/";
        }
        String p = virtualPath.replace('\\', '/').trim();
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        Deque<String> segments = new ArrayDeque<>();
        for (String segment : p.split("/")) {
            if (segment.isEmpty() || segment.equals(".")) {
                continue;
            }
            if (segment.equals("..")) {
                throw ApiException.badRequest("非法路径");
            }
            segments.addLast(segment);
        }
        return "/" + String.join("/", segments);
    }

    /** 判断 a 是否为 b 的前缀路径（按路径段比较） */
    public static boolean isPrefixOrEqual(String prefix, String path) {
        return prefix.equals(path) || path.startsWith(prefix + "/");
    }

    /** 拼接虚拟路径 */
    public static String join(String parent, String name) {
        if ("/".equals(parent)) {
            return "/" + name;
        }
        return parent + "/" + name;
    }

    public List<Mount> mounts() {
        return mountRepository.findAllByOrderBySortOrderAscIdAsc();
    }
}
