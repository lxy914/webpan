package com.liuxy.webpan.album;

import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.storage.VirtualPathResolver;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 相册时间线：按拍摄时间倒序的游标分页接口。
 */
@RestController
@RequestMapping("/api/album")
public class AlbumController {

    private final EntityManager entityManager;
    private final MediaItemRepository mediaItemRepository;
    private final VirtualPathResolver resolver;

    public AlbumController(EntityManager entityManager, MediaItemRepository mediaItemRepository,
                           VirtualPathResolver resolver) {
        this.entityManager = entityManager;
        this.mediaItemRepository = mediaItemRepository;
        this.resolver = resolver;
    }

    public record AlbumItem(Long id, String name, String path, String kind, String mimeType,
                            long size, LocalDateTime takenAt, Integer width, Integer height,
                            Long durationMs) {
    }

    public record Cursor(String takenAt, Long id) {
    }

    public record AlbumPage(List<AlbumItem> items, Cursor nextCursor, boolean hasMore) {
    }

    @GetMapping("/items")
    public AlbumPage items(@RequestParam(defaultValue = "100") int limit,
                           @RequestParam(required = false) String cursorT,
                           @RequestParam(required = false) Long cursorId,
                           @RequestParam(defaultValue = "all") String kind,
                           @RequestParam(required = false) Long mountId) {
        int size = Math.max(1, Math.min(limit, 500));

        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<MediaItem> cq = cb.createQuery(MediaItem.class);
        Root<MediaItem> root = cq.from(MediaItem.class);
        List<Predicate> predicates = new ArrayList<>();
        if (kind != null && !kind.isBlank() && !"all".equals(kind)) {
            predicates.add(cb.equal(root.get("kind"), kind));
        }
        if (mountId != null) {
            predicates.add(cb.equal(root.get("mountId"), mountId));
        }
        if (cursorT != null && !cursorT.isBlank() && cursorId != null) {
            LocalDateTime t = LocalDateTime.parse(cursorT);
            predicates.add(cb.or(
                    cb.lessThan(root.get("takenAt"), t),
                    cb.and(cb.equal(root.get("takenAt"), t), cb.lessThan(root.get("id"), cursorId))));
        }
        cq.where(cb.and(predicates.toArray(new Predicate[0])));
        cq.orderBy(cb.desc(root.get("takenAt")), cb.desc(root.get("id")));

        List<MediaItem> rows = entityManager.createQuery(cq).setMaxResults(size + 1).getResultList();
        boolean hasMore = rows.size() > size;
        List<MediaItem> page = hasMore ? rows.subList(0, size) : rows;

        Map<Long, Mount> mounts = new HashMap<>();
        for (Mount mount : resolver.mounts()) {
            mounts.put(mount.getId(), mount);
        }
        List<AlbumItem> items = new ArrayList<>(page.size());
        for (MediaItem item : page) {
            Mount mount = mounts.get(item.getMountId());
            if (mount == null) {
                continue;
            }
            String virtualPath = mount.getVirtualPath() + ("/".equals(item.getRelPath()) ? "" : item.getRelPath());
            items.add(new AlbumItem(item.getId(), item.getName(), virtualPath, item.getKind(),
                    item.getMimeType(), item.getFileSize(), item.getTakenAt(),
                    item.getWidth(), item.getHeight(), item.getDurationMs()));
        }
        Cursor nextCursor = null;
        if (!page.isEmpty()) {
            MediaItem last = page.get(page.size() - 1);
            nextCursor = new Cursor(last.getTakenAt().toString(), last.getId());
        }
        return new AlbumPage(items, nextCursor, hasMore);
    }

    @GetMapping("/stats")
    public Map<String, Long> stats() {
        long images = mediaItemRepository.countByKind("image");
        long videos = mediaItemRepository.countByKind("video");
        return Map.of("images", images, "videos", videos);
    }
}
