package com.liuxy.webpan.album;

import com.liuxy.webpan.common.ApiException;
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
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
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

    /**
     * 相册时间线分页。
     * <p>
     * 默认按 (takenAt desc, id desc) 返回最新一页，cursorT/cursorId 继续向后（更早）翻页；
     * {@code direction=newer} 时返回 cursor 之后最近的一批（更晚）条目，结果仍保持倒序输出，
     * 用于页面上滑加载更新的照片；{@code from} 为起始锚点（YYYY-MM 或 ISO 时间），用于
     * 月份定位与恢复浏览位置，可选的 {@code fromId} 使同时间戳的锚点条目本身也包含在结果内。
     */
    @GetMapping("/items")
    public AlbumPage items(@RequestParam(defaultValue = "100") int limit,
                           @RequestParam(required = false) String cursorT,
                           @RequestParam(required = false) Long cursorId,
                           @RequestParam(defaultValue = "all") String kind,
                           @RequestParam(required = false) Long mountId,
                           @RequestParam(required = false) String from,
                           @RequestParam(required = false) Long fromId,
                           @RequestParam(defaultValue = "older") String direction) {
        int size = Math.max(1, Math.min(limit, 500));
        boolean newer = "newer".equalsIgnoreCase(direction);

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
        LocalDateTime fromTime = parseFrom(from);
        if (fromTime != null) {
            if (fromId != null) {
                predicates.add(cb.or(
                        cb.lessThan(root.get("takenAt"), fromTime),
                        cb.and(cb.equal(root.get("takenAt"), fromTime),
                                cb.lessThanOrEqualTo(root.get("id"), fromId))));
            } else {
                predicates.add(cb.lessThan(root.get("takenAt"), fromTime));
            }
        } else if (cursorT != null && !cursorT.isBlank() && cursorId != null) {
            LocalDateTime t = LocalDateTime.parse(cursorT);
            if (newer) {
                predicates.add(cb.or(
                        cb.greaterThan(root.get("takenAt"), t),
                        cb.and(cb.equal(root.get("takenAt"), t), cb.greaterThan(root.get("id"), cursorId))));
            } else {
                predicates.add(cb.or(
                        cb.lessThan(root.get("takenAt"), t),
                        cb.and(cb.equal(root.get("takenAt"), t), cb.lessThan(root.get("id"), cursorId))));
            }
        }
        cq.where(cb.and(predicates.toArray(new Predicate[0])));
        if (newer) {
            // 取距锚点最近的一批：升序取 limit+1 条，再反转回时间线倒序
            cq.orderBy(cb.asc(root.get("takenAt")), cb.asc(root.get("id")));
        } else {
            cq.orderBy(cb.desc(root.get("takenAt")), cb.desc(root.get("id")));
        }

        List<MediaItem> rows = entityManager.createQuery(cq).setMaxResults(size + 1).getResultList();
        boolean hasMore = rows.size() > size;
        List<MediaItem> page = hasMore ? new ArrayList<>(rows.subList(0, size)) : rows;
        if (newer) {
            Collections.reverse(page);
        }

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
        // direction=newer 时 client 用返回的首条作为新的向上游标，该 nextCursor 仅供向下翻页续用
        Cursor nextCursor = null;
        if (!page.isEmpty()) {
            MediaItem last = page.get(page.size() - 1);
            nextCursor = new Cursor(last.getTakenAt().toString(), last.getId());
        }
        return new AlbumPage(items, nextCursor, hasMore);
    }

    /** 解析起始锚点：YYYY-MM 表示该月起（即下月 1 日之前），否则按 ISO LocalDateTime 解释 */
    private static LocalDateTime parseFrom(String from) {
        if (from == null || from.isBlank()) {
            return null;
        }
        String value = from.trim();
        try {
            if (value.matches("\\d{4}-\\d{2}")) {
                return YearMonth.parse(value).plusMonths(1).atDay(1).atStartOfDay();
            }
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException e) {
            throw ApiException.badRequest("from 格式错误，应为 YYYY-MM 或 ISO 时间");
        }
    }

    @GetMapping("/stats")
    public Map<String, Long> stats() {
        Map<String, Long> byKind = new HashMap<>();
        for (Object[] row : mediaItemRepository.countGroupByKind()) {
            byKind.put((String) row[0], ((Number) row[1]).longValue());
        }
        return Map.of("images", byKind.getOrDefault("image", 0L), "videos", byKind.getOrDefault("video", 0L));
    }
}
