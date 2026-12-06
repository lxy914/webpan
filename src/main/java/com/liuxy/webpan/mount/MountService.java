package com.liuxy.webpan.mount;

import com.liuxy.webpan.album.AlbumWatcher;
import com.liuxy.webpan.album.MediaItemRepository;
import com.liuxy.webpan.album.MediaScanner;
import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.share.ShareRepository;
import com.liuxy.webpan.storage.VirtualPathResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class MountService {

    private static final Logger log = LoggerFactory.getLogger(MountService.class);

    private final MountRepository mountRepository;
    private final MediaItemRepository mediaItemRepository;
    private final ShareRepository shareRepository;
    private final MediaScanner mediaScanner;
    private final AlbumWatcher albumWatcher;

    public MountService(MountRepository mountRepository, MediaItemRepository mediaItemRepository,
                        ShareRepository shareRepository, MediaScanner mediaScanner,
                        AlbumWatcher albumWatcher) {
        this.mountRepository = mountRepository;
        this.mediaItemRepository = mediaItemRepository;
        this.shareRepository = shareRepository;
        this.mediaScanner = mediaScanner;
        this.albumWatcher = albumWatcher;
    }

    public record MountRequest(String name, String physicalPath, String virtualPath,
                               Boolean albumEnabled, Integer sortOrder) {
    }

    public record MountDto(Long id, String name, String physicalPath, String virtualPath,
                           boolean albumEnabled, int sortOrder, LocalDateTime lastScanAt,
                           long mediaCount, MediaScanner.ScanStatus scan) {
    }

    public List<MountDto> list() {
        // 轮询接口：一次分组查询取回所有计数，不要逐挂载 count
        Map<Long, Long> counts = new HashMap<>();
        for (Object[] row : mediaItemRepository.countGroupByMount()) {
            counts.put(((Number) row[0]).longValue(), ((Number) row[1]).longValue());
        }
        return mountRepository.findAllByOrderBySortOrderAscIdAsc().stream()
                .map(m -> toDto(m, counts.getOrDefault(m.getId(), 0L)))
                .toList();
    }

    public Mount get(long id) {
        return mountRepository.findById(id)
                .orElseThrow(() -> ApiException.notFound("挂载不存在"));
    }

    public MountDto create(MountRequest request) {
        Mount mount = new Mount();
        apply(mount, request);
        mountRepository.save(mount);
        log.info("新增挂载: {} -> {} ({})", mount.getVirtualPath(), mount.getPhysicalPath(), mount.getName());
        if (mount.isAlbumEnabled()) {
            mediaScanner.scanAsync(mount.getId());
            albumWatcher.watch(mount.getId());
        }
        return toDto(mount);
    }

    public MountDto update(long id, MountRequest request) {
        Mount mount = get(id);
        String oldVirtual = mount.getVirtualPath();
        String oldPhysical = mount.getPhysicalPath();
        boolean wasAlbum = mount.isAlbumEnabled();
        apply(mount, request);
        boolean pathChanged = !oldVirtual.equals(mount.getVirtualPath()) || !oldPhysical.equals(mount.getPhysicalPath());
        if (pathChanged) {
            // 路径变化后原有相册索引失效，清空重新扫描
            mediaItemRepository.deleteByMount(id);
            mediaScanner.clearDirStates(id);
            shareRepository.deleteByPath(oldVirtual, oldVirtual + "/%");
            mount.setLastScanAt(null);
            mount.setLastFullSweepAt(null);
        }
        mountRepository.save(mount);
        if (pathChanged) {
            albumWatcher.rewatch(id);   // 旧目录的监听 key 要释放，新路径重新注册
        }
        if (mount.isAlbumEnabled()) {
            if (pathChanged || !wasAlbum) {
                mediaScanner.scanAsync(id);
                albumWatcher.watch(id);
            }
        } else if (wasAlbum) {
            albumWatcher.unwatch(id);
        }
        return toDto(mount);
    }

    @Transactional
    public void delete(long id) {
        Mount mount = get(id);
        albumWatcher.unwatch(id);
        mediaItemRepository.deleteByMount(id);
        mediaScanner.clearDirStates(id);
        shareRepository.deleteByPath(mount.getVirtualPath(), mount.getVirtualPath() + "/%");
        mountRepository.delete(mount);
        log.info("删除挂载: {} ({})", mount.getVirtualPath(), mount.getName());
    }

    public boolean scan(long id) {
        return scan(id, false);
    }

    /** @param full true 时忽略目录指纹，重新比对每个目录 */
    public boolean scan(long id, boolean full) {
        Mount mount = get(id);
        if (!mount.isAlbumEnabled()) {
            throw ApiException.badRequest("该挂载未启用相册扫描");
        }
        return mediaScanner.scanAsync(id, full);
    }

    private void apply(Mount mount, MountRequest request) {
        String name = request.name() == null ? "" : request.name().trim();
        if (name.isEmpty()) {
            throw ApiException.badRequest("名称不能为空");
        }
        String physical = request.physicalPath() == null ? "" : request.physicalPath().trim();
        if (physical.isEmpty()) {
            throw ApiException.badRequest("物理路径不能为空");
        }
        Path path = Path.of(physical).toAbsolutePath().normalize();
        if (!Files.isDirectory(path)) {
            throw ApiException.badRequest("物理路径不存在或不是目录: " + path);
        }
        String virtual = VirtualPathResolver.normalize(request.virtualPath());
        if ("/".equals(virtual)) {
            throw ApiException.badRequest("虚拟路径不能为根目录");
        }
        for (Mount other : mountRepository.findAll()) {
            if (mount.getId() != null && other.getId().equals(mount.getId())) {
                continue;
            }
            if (VirtualPathResolver.isPrefixOrEqual(virtual, other.getVirtualPath())
                    || VirtualPathResolver.isPrefixOrEqual(other.getVirtualPath(), virtual)) {
                throw new ApiException(HttpStatus.CONFLICT, "虚拟路径与已有挂载冲突: " + other.getVirtualPath());
            }
        }
        mount.setName(name);
        mount.setPhysicalPath(path.toString());
        mount.setVirtualPath(virtual);
        mount.setAlbumEnabled(request.albumEnabled() == null || request.albumEnabled());
        mount.setSortOrder(request.sortOrder() == null ? 0 : request.sortOrder());
    }

    private MountDto toDto(Mount mount) {
        return toDto(mount, mediaItemRepository.countByMountId(mount.getId()));
    }

    private MountDto toDto(Mount mount, long mediaCount) {
        return new MountDto(
                mount.getId(),
                mount.getName(),
                mount.getPhysicalPath(),
                mount.getVirtualPath(),
                mount.isAlbumEnabled(),
                mount.getSortOrder(),
                mount.getLastScanAt(),
                mediaCount,
                mediaScanner.status(mount.getId()));
    }
}
