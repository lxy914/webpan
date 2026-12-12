package com.liuxy.webpan.album;

import com.liuxy.webpan.common.ApiException;
import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.storage.VirtualPathResolver;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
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
 * RegisterReflectionForBinding：native image 下 DayCount 作为 JSON 数组元素需要反射 +
 * Jackson 绑定提示（返回值若是 Map<String,Object>，AOT 无法静态推断元素类型）。
 */
@RestController
@RequestMapping("/api/album")
@RegisterReflectionForBinding(MediaItemRepository.DayCount.class)
public class AlbumController {

    private final MediaItemRepository mediaItemRepository;
    private final VirtualPathResolver resolver;

    public AlbumController(MediaItemRepository mediaItemRepository, VirtualPathResolver resolver) {
        this.mediaItemRepository = mediaItemRepository;
        this.resolver = resolver;
    }

    public record AlbumItem(Long id, String name, String path, String kind, String mimeType,
                            long size, LocalDateTime takenAt, Integer width, Integer height,
                            Long durationMs, String takenSource) {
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

        LocalDateTime fromTime = parseFrom(from);
        LocalDateTime cursorTime = null;
        if (fromTime == null && cursorT != null && !cursorT.isBlank() && cursorId != null) {
            cursorTime = LocalDateTime.parse(cursorT);
        }

        List<MediaItem> rows = mediaItemRepository.findPage(size + 1, kind, mountId,
                fromTime, fromId, cursorTime, cursorId, newer);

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
                    item.getWidth(), item.getHeight(), item.getDurationMs(), item.getTakenSource()));
        }
        // direction=newer 时 client 用返回的首条作为新的向上游标，该 nextCursor 仅供向下翻页续用
        Cursor nextCursor = null;
        if (!page.isEmpty()) {
            MediaItem last = page.get(page.size() - 1);
            nextCursor = new Cursor(last.getTakenAt().toString(), last.getId());
        }
        return new AlbumPage(items, nextCursor, hasMore);
    }

    /** 解析起始锚点：YYYY-MM 表示该月起（即下月 1 日之前），YYYY-MM-DD 表示该日结束，否则按 ISO LocalDateTime 解释 */
    private static LocalDateTime parseFrom(String from) {
        if (from == null || from.isBlank()) {
            return null;
        }
        String value = from.trim();
        try {
            if (value.matches("\\d{4}-\\d{2}")) {
                return YearMonth.parse(value).plusMonths(1).atDay(1).atStartOfDay();
            }
            if (value.matches("\\d{4}-\\d{2}-\\d{2}")) {
                return LocalDate.parse(value).plusDays(1).atStartOfDay();
            }
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException e) {
            throw ApiException.badRequest("from 格式错误，应为 YYYY-MM、YYYY-MM-DD 或 ISO 时间");
        }
    }

    @GetMapping("/stats")
    public Map<String, Long> stats() {
        Map<String, Long> byKind = mediaItemRepository.countByKind();
        return Map.of("images", byKind.getOrDefault("image", 0L), "videos", byKind.getOrDefault("video", 0L));
    }

    /** 时间轴：按日条目数（倒序），供前端可拖动时间轴显示年月日并定位 */
    @GetMapping("/timeline")
    public List<MediaItemRepository.DayCount> timeline(@RequestParam(defaultValue = "all") String kind,
                                                       @RequestParam(required = false) Long mountId) {
        return mediaItemRepository.countByDay(kind, mountId);
    }
}
