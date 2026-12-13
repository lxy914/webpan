package com.liuxy.webpan.album;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Directory;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifDirectoryBase;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.ExifSubIFDDirectory;
import com.drew.metadata.gif.GifHeaderDirectory;
import com.drew.metadata.heif.HeifDirectory;
import com.drew.metadata.jpeg.JpegDirectory;
import com.drew.metadata.mov.QuickTimeDirectory;
import com.drew.metadata.mov.media.QuickTimeVideoDirectory;
import com.drew.metadata.mp4.Mp4Directory;
import com.drew.metadata.mp4.media.Mp4VideoDirectory;
import com.drew.metadata.png.PngDirectory;
import com.drew.metadata.webp.WebpDirectory;
import com.liuxy.webpan.fs.MediaTypes;
import com.liuxy.webpan.media.FfprobeReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 提取图片/视频的拍摄时间、尺寸、时长与方向。
 * <p>
 * 图片：ExifSubIFD 的 DateTimeOriginal / DateTimeDigitized &gt; IFD0 的 DateTime（老照片与
 * 部分导出工具只写这里）&gt; 文件名日期 &gt; 文件修改时间。
 * 视频：容器 creation_time（mp4/mov，metadata-extractor 直接给）&gt; ffprobe（mkv/webm/avi 等
 * 它不支持的容器）&gt; 文件名日期 &gt; 文件修改时间。
 * <p>
 * 时间一律存“本地墙上时间”：EXIF 与文件名本身不带时区，原样保留；容器时间是 UTC，
 * 先换算成本地时区再存，否则晚上拍的视频会被归到前一天。
 * 取值逻辑变更时把 {@link #READER_VERSION} 加一，扫描器会重读一次存量条目。
 * 若以后要支持只写 XMP 的导出件，需显式添加 com.adobe.xmp:xmpcore 依赖后读 XmpDirectory。
 */
@Service
public class MediaMetadataReader {

    private static final Logger log = LoggerFactory.getLogger(MediaMetadataReader.class);

    /** 元数据取值逻辑版本，与 media_item.meta_version 对应 */
    public static final int READER_VERSION = 3;

    /**
     * 宽松解析：容忍缺秒（{@code 2023:01:28 15:53}）、只有日期（{@code 2023:01:28}）、
     * 非零填充、{@code - / .} 分隔，也覆盖 ISO 的 {@code 2023-01-28T15:53:43+08:00}。
     */
    private static final Pattern EXIF_DATE = Pattern.compile(
            "(?<!\\d)(\\d{4})[:\\-/.](\\d{1,2})[:\\-/.](\\d{1,2})(?:[ T](\\d{1,2}):(\\d{1,2})(?::(\\d{1,2}))?)?(?!\\d)");

    /*
     * 文件名日期模式（无时区，按本地时间原样保留）：
     *   IMG_20240102_030405、20240102030405、Screenshot_2024-01-02-03-04-05、
     *   QQ_2026-12-08_09-03-33、2024-01-02 03:04:05
     */
    private static final Pattern NAME_DATE_TIME = Pattern.compile(
            "(?<!\\d)(19|20)(\\d{2})[-_./]?(\\d{2})[-_./]?(\\d{2})[-_ T]*(\\d{2})[-_:.]?(\\d{2})[-_:.]?(\\d{2})(?!\\d)");

    /** 文件名里只有日期（2024-01-02 / 20240102），时间记为 00:00:00 */
    private static final Pattern NAME_DATE_ONLY = Pattern.compile(
            "(?<!\\d)(19|20)(\\d{2})[-_./]?(0[1-9]|1[0-2])[-_./]?(0[1-9]|[12]\\d|3[01])(?!\\d)");

    /** 长数字段：14/17 位紧凑日期、13 位毫秒时间戳、10 位秒时间戳 */
    private static final Pattern NAME_DIGITS = Pattern.compile("\\d{10,17}");

    /**
     * 数字段左侧贴着字母时，要求以这些已知的设备/应用前缀结尾才当作时间戳看，
     * 否则 hash、订单号一类的随机数字很容易凑出合法时间。
     */
    private static final Set<String> NAME_PREFIXES = Set.of(
            "mmexport", "wx_camera", "wxsharerecord", "weixin", "wechat", "qqimage", "qpic", "qqfile",
            "screenshot", "screen_shot", "camera", "photo", "pic", "img", "image",
            "vid", "video", "svid", "mov", "dsc", "pxl", "export", "time", "shot", "clip");

    /**
     * PixelXDimension / PixelYDimension：IFD0 中明确描述主图的像素尺寸。
     * metadata-extractor 2.19 的 ExifDirectoryBase 没有给出常量，这里直接写标准标签号。
     */
    private static final int TAG_PIXEL_X_DIMENSION = 37406;
    private static final int TAG_PIXEL_Y_DIMENSION = 37407;

    /** orientation: EXIF 方向值 1-8（取自 IFD0；缩略图由 ffmpeg 自动转正）；takenAt 必有值 */
    public record Meta(LocalDateTime takenAt, String source, Integer width, Integer height,
                       Long durationMs, Integer orientation, String mime) {
    }

    private final FfprobeReader ffprobe;

    public MediaMetadataReader(FfprobeReader ffprobe) {
        this.ffprobe = ffprobe;
    }

    public Meta read(Path file, String kind, LocalDateTime fallback) {
        LocalDateTime takenAt = null;
        String source = null;
        Integer width = null;
        Integer height = null;
        Long durationMs = null;
        Integer orientation = null;

        Metadata metadata = null;
        // 扩展名不可信（本库 14 个 .png 实为 HEIC、16 个 .jpg 实为 PNG），按魔数定真实格式
        String sniffedMime = MediaTypes.sniffMime(file);
        try {
            metadata = ImageMetadataReader.readMetadata(file.toFile());
        } catch (Exception e) {
            log.debug("读取媒体元数据失败: {} ({})", file, e.getMessage());
        }

        if (metadata != null) {
            try {
                if ("image".equals(kind)) {
                    DateHit hit = imageDate(metadata);
                    if (hit != null) {
                        takenAt = hit.at();
                        source = hit.source();
                    }
                } else if ("video".equals(kind)) {
                    LocalDateTime container = containerDate(metadata);
                    if (container != null) {
                        takenAt = container;
                        source = "video";
                    }
                    durationMs = containerDuration(metadata);
                    int[] videoSize = containerSize(metadata);
                    if (videoSize != null) {
                        width = videoSize[0];
                        height = videoSize[1];
                    }
                }
                orientation = orientation(metadata);
                if (width == null || height == null) {
                    int[] wh = encodedSize(metadata);
                    if (wh != null) {
                        width = wh[0];
                        height = wh[1];
                    }
                }
            } catch (RuntimeException e) {
                // 个别损坏文件的标签值类型不对，取到什么算什么，不让它影响整轮扫描
                log.debug("解析元数据标签异常: {} ({})", file, e.toString());
            }
        }

        // 容器读不出日期或时长的视频（mkv / webm / avi / flv…）再问 ffprobe
        if ("video".equals(kind) && (takenAt == null || durationMs == null)) {
            FfprobeReader.Info info = ffprobe.probe(file);
            if (info != null) {
                if (takenAt == null) {
                    takenAt = credible(info.creationTime());
                    if (takenAt != null) {
                        source = "ffprobe";
                    }
                }
                if (durationMs == null) {
                    durationMs = info.durationMs();
                }
            }
        }

        if (takenAt == null) {
            takenAt = parseFileNameDate(file.getFileName().toString());
            if (takenAt != null) {
                source = "filename";
            }
        }
        if (takenAt == null) {
            takenAt = fallback;
            source = "mtime";
        }
        return new Meta(takenAt, source, positive(width), positive(height), durationMs, orientation, sniffedMime);
    }

    /* ------------------------------------------------------------ 图片时间 */

    /** 命中时间与对应的来源标记 */
    private record DateHit(LocalDateTime at, String source) {
    }

    private static DateHit imageDate(Metadata metadata) {
        ExifSubIFDDirectory sub = metadata.getFirstDirectoryOfType(ExifSubIFDDirectory.class);
        ExifIFD0Directory ifd0 = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
        // 1) SubIFD：DateTimeOriginal 最接近真实拍摄时间，其次 Digitized
        LocalDateTime fromSub = sub == null ? null
                : credible(firstParsed(sub, ExifDirectoryBase.TAG_DATETIME_ORIGINAL,
                        ExifDirectoryBase.TAG_DATETIME_DIGITIZED));
        if (fromSub != null) {
            return new DateHit(fromSub, "exif");
        }
        // 2) IFD0：只写 Date/Time(306) 的老照片、扫描件与部分导出工具
        LocalDateTime fromIfd0 = ifd0 == null ? null
                : credible(firstParsed(ifd0, ExifDirectoryBase.TAG_DATETIME_ORIGINAL,
                        ExifDirectoryBase.TAG_DATETIME));
        return fromIfd0 == null ? null : new DateHit(fromIfd0, "exif0");
    }

    /** 同一目录里按标签顺序取第一个能解析成功的时间 */
    private static LocalDateTime firstParsed(Directory dir, int... tagTypes) {
        for (int tag : tagTypes) {
            LocalDateTime t = parseExifDate(dir.getString(tag));
            if (t != null) {
                return t;
            }
        }
        return null;
    }

    /**
     * 解析 EXIF 时间字符串，无时区即视为本地时间原样保留。
     * 扫描器判断“文件名日期能否升级旧行”时也复用这个方法。
     */
    public static LocalDateTime parseExifDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Matcher matcher = EXIF_DATE.matcher(value);
        if (!matcher.find()) {
            return null;
        }
        try {
            int year = Integer.parseInt(matcher.group(1));
            int month = Integer.parseInt(matcher.group(2));
            int day = Integer.parseInt(matcher.group(3));
            int hour = matcher.group(4) == null ? 0 : Integer.parseInt(matcher.group(4));
            int minute = matcher.group(5) == null ? 0 : Integer.parseInt(matcher.group(5));
            int second = matcher.group(6) == null ? 0 : Integer.parseInt(matcher.group(6));
            if (year < 1900 || month < 1 || month > 12 || day < 1 || day > 31
                    || hour > 23 || minute > 59 || second > 60) {
                return null;
            }
            return LocalDateTime.of(year, month, day, hour, minute, second);
        } catch (Exception e) {
            return null;   // 非法日期（2 月 30 日等）
        }
    }

    /** 早于此日期的视为“没写时间”的哨兵值 */
    private static final java.time.LocalDate MIN_CREDIBLE_DATE = java.time.LocalDate.of(1970, 1, 3);

    /**
     * 可信度闸门，不成立就当没读到、继续往下兜底：
     * <ul>
     *   <li>MP4/MOV 的空 creation_time 会落到 1904-01-01，Unix 零值落到 1970-01-01，
     *       换算本地时区还会带几个小时偏差，所以下限取 1970-01-03 一次挡住；</li>
     *   <li>晚于今天 +2 天一定是相机时钟没调对。</li>
     * </ul>
     * 代价：1970 年前拍的胶片如果写了早年 EXIF 日期会被忽略（退回文件名/修改时间），
     * 这比把上千条垃圾日期丢到时间线两端划算。
     */
    static LocalDateTime credible(LocalDateTime t) {
        if (t == null) {
            return null;
        }
        if (t.toLocalDate().isBefore(MIN_CREDIBLE_DATE) || t.isAfter(LocalDateTime.now().plusDays(2))) {
            return null;
        }
        return t;
    }

    /* ------------------------------------------------------------ 视频信息 */

    private static LocalDateTime containerDate(Metadata metadata) {
        Mp4Directory mp4 = metadata.getFirstDirectoryOfType(Mp4Directory.class);
        if (mp4 != null) {
            LocalDateTime t = credible(toLocal(mp4, Mp4Directory.TAG_CREATION_TIME));
            if (t != null) {
                return t;
            }
        }
        QuickTimeDirectory qt = metadata.getFirstDirectoryOfType(QuickTimeDirectory.class);
        return qt == null ? null : credible(toLocal(qt, QuickTimeDirectory.TAG_CREATION_TIME));
    }

    /** 容器时间是 UTC，换算成扫描机所在时区的墙上时间 */
    private static LocalDateTime toLocal(Directory dir, int tagType) {
        Object value = dir.containsTag(tagType) ? dir.getObject(tagType) : null;
        if (value instanceof Date date) {
            return LocalDateTime.ofInstant(date.toInstant(), ZoneId.systemDefault());
        }
        return value == null ? null : parseExifDate(value.toString());
    }

    private static Long containerDuration(Metadata metadata) {
        Mp4Directory mp4 = metadata.getFirstDirectoryOfType(Mp4Directory.class);
        if (mp4 != null) {
            Long ms = secondsToMs(doubleOf(mp4, Mp4Directory.TAG_DURATION_SECONDS));
            if (ms != null) {
                return ms;
            }
        }
        QuickTimeDirectory qt = metadata.getFirstDirectoryOfType(QuickTimeDirectory.class);
        if (qt != null) {
            Long ms = secondsToMs(doubleOf(qt, QuickTimeDirectory.TAG_DURATION_SECONDS));
            if (ms != null) {
                return ms;
            }
            // 老 MOV 只有 timescale 原始值
            Double raw = doubleOf(qt, QuickTimeDirectory.TAG_DURATION);
            Long scale = longOf(qt, QuickTimeDirectory.TAG_MEDIA_TIME_SCALE);
            if (raw != null && scale != null && scale > 0) {
                return Math.round(raw / scale * 1000);
            }
        }
        return null;
    }

    private static int[] containerSize(Metadata metadata) {
        Mp4VideoDirectory mp4Video = metadata.getFirstDirectoryOfType(Mp4VideoDirectory.class);
        if (mp4Video != null) {
            int[] wh = pair(mp4Video.getInteger(Mp4VideoDirectory.TAG_WIDTH),
                    mp4Video.getInteger(Mp4VideoDirectory.TAG_HEIGHT));
            if (wh != null) {
                return wh;
            }
        }
        QuickTimeVideoDirectory qtVideo = metadata.getFirstDirectoryOfType(QuickTimeVideoDirectory.class);
        if (qtVideo != null) {
            int[] wh = pair(qtVideo.getInteger(QuickTimeVideoDirectory.TAG_WIDTH),
                    qtVideo.getInteger(QuickTimeVideoDirectory.TAG_HEIGHT));
            if (wh != null) {
                return wh;
            }
        }
        return null;
    }

    /** 方向值规范位置是 IFD0（SubIFD 偶有重复写入，作兜底） */
    private static Integer orientation(Metadata metadata) {
        ExifIFD0Directory ifd0 = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
        if (ifd0 != null) {
            Integer v = credibleOrientation(ifd0.getInteger(ExifDirectoryBase.TAG_ORIENTATION));
            if (v != null) {
                return v;
            }
        }
        ExifSubIFDDirectory sub = metadata.getFirstDirectoryOfType(ExifSubIFDDirectory.class);
        return sub == null ? null : credibleOrientation(sub.getInteger(ExifDirectoryBase.TAG_ORIENTATION));
    }

    /* ------------------------------------------------------------ 图片尺寸 */

    /**
     * 真实编码尺寸，优先各格式自己的头信息。
     * SubIFD 的 ExifImageWidth/Height 常常是内嵌缩略图尺寸（实测有相机写 320×240，
     * 而 JPEG 头里是 2048×1536），所以只放最后。
     */
    private static int[] encodedSize(Metadata metadata) {
        JpegDirectory jpeg = metadata.getFirstDirectoryOfType(JpegDirectory.class);
        if (jpeg != null) {
            int[] wh = pair(jpeg.getInteger(JpegDirectory.TAG_IMAGE_WIDTH),
                    jpeg.getInteger(JpegDirectory.TAG_IMAGE_HEIGHT));
            if (wh != null) {
                return wh;
            }
        }
        PngDirectory png = metadata.getFirstDirectoryOfType(PngDirectory.class);
        if (png != null) {
            int[] wh = pair(png.getInteger(PngDirectory.TAG_IMAGE_WIDTH),
                    png.getInteger(PngDirectory.TAG_IMAGE_HEIGHT));
            if (wh != null) {
                return wh;
            }
        }
        GifHeaderDirectory gif = metadata.getFirstDirectoryOfType(GifHeaderDirectory.class);
        if (gif != null) {
            int[] wh = pair(gif.getInteger(GifHeaderDirectory.TAG_IMAGE_WIDTH),
                    gif.getInteger(GifHeaderDirectory.TAG_IMAGE_HEIGHT));
            if (wh != null) {
                return wh;
            }
        }
        WebpDirectory webp = metadata.getFirstDirectoryOfType(WebpDirectory.class);
        if (webp != null) {
            int[] wh = pair(intOf(webp, WebpDirectory.TAG_IMAGE_WIDTH),
                    intOf(webp, WebpDirectory.TAG_IMAGE_HEIGHT));
            if (wh != null) {
                return wh;
            }
        }
        HeifDirectory heif = metadata.getFirstDirectoryOfType(HeifDirectory.class);
        if (heif != null) {
            int[] wh = pair(intOf(heif, HeifDirectory.TAG_IMAGE_WIDTH),
                    intOf(heif, HeifDirectory.TAG_IMAGE_HEIGHT));
            if (wh != null) {
                return wh;
            }
        }
        ExifIFD0Directory ifd0 = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
        if (ifd0 != null) {
            // PixelX/YDimension 明确记录主图尺寸，比 ExifImageWidth 可靠
            int[] wh = pair(ifd0.getInteger(TAG_PIXEL_X_DIMENSION),
                    ifd0.getInteger(TAG_PIXEL_Y_DIMENSION));
            if (wh == null) {
                wh = pair(ifd0.getInteger(ExifDirectoryBase.TAG_IMAGE_WIDTH),
                        ifd0.getInteger(ExifDirectoryBase.TAG_IMAGE_HEIGHT));
            }
            if (wh != null) {
                return wh;
            }
        }
        ExifSubIFDDirectory sub = metadata.getFirstDirectoryOfType(ExifSubIFDDirectory.class);
        return sub == null ? null
                : pair(sub.getInteger(ExifDirectoryBase.TAG_EXIF_IMAGE_WIDTH),
                        sub.getInteger(ExifDirectoryBase.TAG_EXIF_IMAGE_HEIGHT));
    }

    private static int[] pair(Integer width, Integer height) {
        Integer w = positive(width);
        Integer h = positive(height);
        return w != null && h != null ? new int[]{w, h} : null;
    }

    private static Integer positive(Integer v) {
        return v != null && v > 0 ? v : null;
    }

    private static Integer credibleOrientation(Integer v) {
        return v != null && v >= 1 && v <= 8 ? v : null;
    }

    private static Integer intOf(Directory dir, int tagType) {
        return dir.containsTag(tagType) ? dir.getInteger(tagType) : null;
    }

    private static Long longOf(Directory dir, int tagType) {
        Integer v = intOf(dir, tagType);
        return v == null ? null : v.longValue();
    }

    private static Double doubleOf(Directory dir, int tagType) {
        return dir.containsTag(tagType) ? dir.getDoubleObject(tagType) : null;
    }

    private static Long secondsToMs(Double seconds) {
        return seconds != null && seconds > 0 ? Math.round(seconds * 1000) : null;
    }

    /* ------------------------------------------------------------ 文件名 */

    /**
     * 从文件名解析日期（元数据缺失时的兜底），支持常见相机、截图与微信/QQ 导出命名。
     * 返回 null 表示文件名里没有可用日期，调用方继续退回文件修改时间。
     * 这里的取值范围比元数据更严格：1990 年至今，未来日期一律不信。
     */
    public static LocalDateTime parseFileNameDate(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String base = stripExtension(name);
        Matcher matcher = NAME_DATE_TIME.matcher(base);
        if (matcher.find()) {
            LocalDateTime t = buildDate(matcher.group(1) + matcher.group(2), matcher.group(3),
                    matcher.group(4), matcher.group(5), matcher.group(6), matcher.group(7));
            if (t != null) {
                return t;
            }
        }
        matcher = NAME_DATE_ONLY.matcher(base);
        if (matcher.find()) {
            LocalDateTime t = buildDate(matcher.group(1) + matcher.group(2), matcher.group(3),
                    matcher.group(4), "00", "00", "00");
            if (t != null) {
                return t;
            }
        }
        return epochFromDigits(base);
    }

    /**
     * 14/17 位紧凑日期与 13/10 位时间戳。数字段要求：右邻不能是字母或数字；
     * 左边贴着字母时必须是已知前缀；主名整串都是数字的（QQ 图片 id 一类）不当时间戳。
     */
    private static LocalDateTime epochFromDigits(String base) {
        Matcher matcher = NAME_DIGITS.matcher(base);
        boolean allDigits = !base.chars().anyMatch(Character::isLetter);
        while (matcher.find()) {
            String digits = matcher.group();
            if (!rightSideOk(base, matcher.end())) {
                continue;
            }
            boolean prefixed = !Character.isLetter(charAt(base, matcher.start() - 1))
                    || afterKnownPrefix(base.substring(0, matcher.start()));
            if (!prefixed) {
                continue;
            }
            switch (digits.length()) {
                case 17, 14 -> {
                    LocalDateTime t = buildDate(digits.substring(0, 4), digits.substring(4, 6),
                            digits.substring(6, 8), digits.substring(8, 10), digits.substring(10, 12),
                            digits.substring(12, 14));
                    if (t != null) {
                        return t;
                    }
                }
                case 13 -> {
                    if (!allDigits) {
                        LocalDateTime t = fromEpoch(digits, 1L);   // 13 位已是毫秒
                        if (t != null) {
                            return t;
                        }
                    }
                }
                case 10 -> {
                    // 10 位秒级时间戳歧义最大，必须紧跟在已知设备/应用前缀后面才认
                    if (afterKnownPrefix(base.substring(0, matcher.start()))) {
                        LocalDateTime t = fromEpoch(digits, 1000L);   // 10 位是秒
                        if (t != null) {
                            return t;
                        }
                    }
                }
                default -> {
                    // 其余长度（11/12/15/16 位）不猜
                }
            }
        }
        return null;
    }

    private static LocalDateTime fromEpoch(String digits, long scaleMillis) {
        try {
            LocalDateTime t = LocalDateTime.ofInstant(
                    Instant.ofEpochMilli(Long.parseLong(digits) * scaleMillis), ZoneId.systemDefault());
            return t.getYear() >= 1990 && !t.isAfter(LocalDateTime.now()) ? t : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean rightSideOk(String base, int end) {
        char next = charAt(base, end);
        return next == 0 || (!Character.isLetter(next) && !Character.isDigit(next));
    }

    private static boolean afterKnownPrefix(String head) {
        String lower = head.toLowerCase(Locale.ROOT);
        for (String prefix : NAME_PREFIXES) {
            if (lower.endsWith(prefix) || lower.endsWith(prefix + "_")
                    || lower.endsWith(prefix + "-") || lower.endsWith(prefix + ".")) {
                return true;
            }
        }
        return false;
    }

    private static char charAt(String text, int index) {
        return index >= 0 && index < text.length() ? text.charAt(index) : 0;
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static LocalDateTime buildDate(String year, String month, String day,
                                          String hour, String minute, String second) {
        try {
            LocalDateTime t = LocalDateTime.of(Integer.parseInt(year), Integer.parseInt(month),
                    Integer.parseInt(day), Integer.parseInt(hour), Integer.parseInt(minute),
                    Integer.parseInt(second));
            return plausibleName(t) ? t : null;
        } catch (Exception e) {
            return null;   // 非法日期（2 月 30 日等）
        }
    }

    /** 文件名里的日期不会晚于今天：设备时钟超前的写法不值得相信 */
    private static boolean plausibleName(LocalDateTime t) {
        return t.getYear() >= 1990 && !t.isAfter(LocalDateTime.now());
    }
}
