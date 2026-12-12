package com.liuxy.webpan.media;

import com.liuxy.webpan.config.WebpanProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * ffprobe 兜底读取容器创建时间与时长。
 * <p>
 * metadata-extractor 覆盖 mp4/mov/heif 等 ISO-BMFF 与常见图片格式，但 mkv/webm/avi/flv
 * 这些容器它读不了；这类文件只能靠 ffprobe。因此这里只作为补充路径，且结果会随
 * {@code meta_version} 落库，一个文件一生只探一次。
 */
@Service
public class FfprobeReader {

    private static final Logger log = LoggerFactory.getLogger(FfprobeReader.class);
    private static final long TIMEOUT_SECONDS = 10;
    /** 非 ISO 形态的兜底格式（按顺序试） */
    private static final List<String> PATTERNS = List.of(
            "yyyy-MM-dd HH:mm:ss", "yyyy/MM/dd HH:mm:ss", "MM/dd/yyyy HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm:ss", "yyyyMMddHHmmss", "yyyy-MM-dd", "yyyy/MM/dd");

    /**
     * @param creationTime 已换算为本地墙上时间（容器里通常是 UTC，直接取原值会把晚上拍的视频归到前一天）
     * @param durationMs   时长毫秒，读不到为空
     */
    public record Info(LocalDateTime creationTime, Long durationMs) {
    }

    private final WebpanProperties props;
    /** null = 尚未探测；空串 = 已确认不可用（进程内不再重试，重启后恢复） */
    private volatile String resolved = null;

    public FfprobeReader(WebpanProperties props) {
        this.props = props;
    }

    /** 读不到返回 null，调用方继续走文件名/修改时间兜底 */
    public Info probe(Path file) {
        String exe = executable();
        if (exe == null) {
            return null;
        }
        List<String> lines;
        try {
            lines = run(List.of(exe, "-v", "error", "-print_format", "default=noprint_wrappers=1",
                    "-show_entries", "format=duration:format_tags=creation_time", file.toString()));
        } catch (IOException e) {
            log.debug("ffprobe 启动失败: {}", e.getMessage());
            markUnavailable();
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        LocalDateTime created = null;
        Long durationMs = null;
        for (String line : lines) {
            int eq = line.indexOf('=');
            if (eq < 0) {
                continue;
            }
            String key = line.substring(0, eq).trim();
            String value = line.substring(eq + 1).trim();
            if (key.endsWith("creation_time") && created == null) {
                created = parseCreationTime(value);
            } else if (key.equals("duration") && durationMs == null) {
                durationMs = parseDurationMs(value);
            }
        }
        if (created == null && durationMs == null) {
            return null;
        }
        return new Info(created, durationMs);
    }

    /** 服务是否可用（供日志与测试判断） */
    public boolean available() {
        return executable() != null;
    }

    /**
     * 解析容器 creation_time。
     * 带 Z 或 ±hh:mm 的按绝对时间换算到本地时区；无时区的原样当本地时间。
     */
    public static LocalDateTime parseCreationTime(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        try {
            return OffsetDateTime.parse(text).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        } catch (Exception ignored) {
            // 不是 ISO 带时区形态，继续试本地形态
        }
        try {
            return LocalDateTime.parse(text.replace(' ', 'T'));
        } catch (Exception ignored) {
            // 再试常见非 ISO 写法
        }
        for (String pattern : PATTERNS) {
            try {
                java.time.format.DateTimeFormatter formatter = java.time.format.DateTimeFormatter.ofPattern(pattern);
                if (pattern.indexOf('H') >= 0 || pattern.indexOf('m') >= 0) {
                    return LocalDateTime.parse(text, formatter);
                }
                return java.time.LocalDate.parse(text, formatter).atStartOfDay();
            } catch (Exception ignored) {
                // 换下一个格式
            }
        }
        return null;
    }

    /** "16.730000" 秒 → 毫秒；ffprobe 偶发 "N/A" */
    public static Long parseDurationMs(String value) {
        if (value == null || value.isBlank() || "N/A".equalsIgnoreCase(value.trim())) {
            return null;
        }
        try {
            double seconds = Double.parseDouble(value.trim());
            return seconds > 0 ? Math.round(seconds * 1000) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void markUnavailable() {
        resolved = "";
    }

    private String executable() {
        String cached = resolved;
        if (cached != null) {
            return cached.isEmpty() ? null : cached;
        }
        synchronized (this) {
            if (resolved != null) {
                return resolved.isEmpty() ? null : resolved;
            }
            String found = locate();
            resolved = found == null ? "" : found;
            if (found == null) {
                log.debug("ffprobe 不可用，视频日期将退回文件名/修改时间（webpan.ffmpeg-path={})",
                        props.ffmpegPath());
            } else {
                log.info("ffprobe 就绪: {}", found);
            }
            return found;
        }
    }

    /** 先取 ffmpeg 同目录的 ffprobe，再退回 PATH */
    private String locate() {
        String ffmpeg = props.ffmpegPath();
        if (ffmpeg != null && !ffmpeg.isBlank()) {
            Path configured = Path.of(ffmpeg);
            Path parent = configured.getParent();
            if (parent != null) {
                boolean windows = configured.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".exe");
                Path sibling = parent.resolve(windows ? "ffprobe.exe" : "ffprobe");
                if (Files.isRegularFile(sibling)) {
                    return sibling.toString();
                }
            }
            // 配置里写的就是 ffprobe 本身
            if (configured.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("ffprobe")
                    && Files.isRegularFile(configured)) {
                return configured.toString();
            }
        }
        String plain = onPath(isWindows() ? "ffprobe.exe" : "ffprobe");
        if (plain != null) {
            return plain;
        }
        return onPath(isWindows() ? "ffprobe" : "ffprobe");
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static String onPath(String name) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) {
            return null;
        }
        for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
            if (dir.isBlank()) {
                continue;
            }
            Path cand = Path.of(dir).resolve(name);
            if (Files.isRegularFile(cand)) {
                return cand.toString();
            }
        }
        return null;
    }

    private List<String> run(List<String> command) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(new ArrayList<>(command));
        pb.redirectErrorStream(false);
        Process process = pb.start();
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        }
        if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            log.debug("ffprobe 超时: {}", command.get(command.size() - 1));
            return List.of();
        }
        return lines;
    }

    /** 便于测试：清掉可用性与路径缓存 */
    void reset() {
        resolved = null;
    }
}
