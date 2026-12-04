package com.liuxy.webpan.album;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifDirectoryBase;
import com.drew.metadata.exif.ExifSubIFDDirectory;
import com.drew.metadata.file.FileTypeDirectory;
import com.drew.metadata.mov.QuickTimeDirectory;
import com.drew.metadata.mov.media.QuickTimeVideoDirectory;
import com.drew.metadata.png.PngDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 提取图片/视频的拍摄时间与尺寸信息。
 * 优先级：EXIF 拍摄时间 > 视频 creation_time > 文件修改时间。
 */
@Service
public class MediaMetadataReader {

    private static final Logger log = LoggerFactory.getLogger(MediaMetadataReader.class);

    private static final Pattern EXIF_DATE =
            Pattern.compile("(\\d{4})[:\\-](\\d{2})[:\\-](\\d{2})[ T](\\d{2}):(\\d{2}):(\\d{2})");

    /** orientation: EXIF 方向值 1-8，供缩略图旋转使用；takenAt 必有值 */
    public record Meta(LocalDateTime takenAt, String source, Integer width, Integer height,
                       Long durationMs, Integer orientation) {
    }

    public Meta read(Path file, String kind, LocalDateTime fallback) {
        LocalDateTime takenAt = null;
        String source = null;
        Integer width = null;
        Integer height = null;
        Long durationMs = null;
        Integer orientation = null;
        try {
            Metadata metadata = ImageMetadataReader.readMetadata(file.toFile());
            if ("image".equals(kind)) {
                ExifSubIFDDirectory exif = metadata.getFirstDirectoryOfType(ExifSubIFDDirectory.class);
                if (exif != null) {
                    takenAt = parseExifDate(exif.getString(ExifDirectoryBase.TAG_DATETIME_ORIGINAL));
                    if (takenAt == null) {
                        takenAt = parseExifDate(exif.getString(ExifDirectoryBase.TAG_DATETIME_DIGITIZED));
                    }
                    if (takenAt != null) {
                        source = "exif";
                    }
                    Integer ov = exif.getInteger(ExifDirectoryBase.TAG_ORIENTATION);
                    orientation = ov;
                    width = exif.getInteger(ExifDirectoryBase.TAG_EXIF_IMAGE_WIDTH);
                    height = exif.getInteger(ExifDirectoryBase.TAG_EXIF_IMAGE_HEIGHT);
                }
            } else if ("video".equals(kind)) {
                QuickTimeDirectory qt = metadata.getFirstDirectoryOfType(QuickTimeDirectory.class);
                if (qt != null) {
                    Date created = qt.getDate(QuickTimeDirectory.TAG_CREATION_TIME);
                    if (created != null) {
                        LocalDateTime t = LocalDateTime.ofInstant(created.toInstant(), ZoneId.systemDefault());
                        if (t.getYear() >= 1970 && t.isBefore(LocalDateTime.now().plusYears(1))) {
                            takenAt = t;
                            source = "video";
                        }
                    }
                    Double duration = qt.getDoubleObject(QuickTimeDirectory.TAG_DURATION);
                    if (duration != null && duration > 0) {
                        durationMs = Math.round(duration * 1000);
                    }
                }
                QuickTimeVideoDirectory video = metadata.getFirstDirectoryOfType(QuickTimeVideoDirectory.class);
                if (video != null) {
                    width = video.getInteger(QuickTimeVideoDirectory.TAG_WIDTH);
                    height = video.getInteger(QuickTimeVideoDirectory.TAG_HEIGHT);
                }
            }
            if (width == null || width <= 0) {
                PngDirectory png = metadata.getFirstDirectoryOfType(PngDirectory.class);
                if (png != null) {
                    width = png.getInteger(PngDirectory.TAG_IMAGE_WIDTH);
                    height = png.getInteger(PngDirectory.TAG_IMAGE_HEIGHT);
                }
            }
        } catch (Exception e) {
            log.debug("读取媒体元数据失败: {} ({})", file, e.getMessage());
        }
        if (takenAt == null) {
            takenAt = fallback;
            source = "mtime";
        }
        return new Meta(takenAt, source, positive(width), positive(height), durationMs, orientation);
    }

    private static Integer positive(Integer v) {
        return v != null && v > 0 ? v : null;
    }

    /** 解析 EXIF 时间字符串（无时区，视为本地时间原样保留） */
    public static LocalDateTime parseExifDate(String value) {
        if (value == null) {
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
            int hour = Integer.parseInt(matcher.group(4));
            int minute = Integer.parseInt(matcher.group(5));
            int second = Integer.parseInt(matcher.group(6));
            if (year < 1900 || month < 1 || month > 12 || day < 1 || day > 31) {
                return null;
            }
            return LocalDateTime.of(year, month, day, hour, minute, second);
        } catch (Exception e) {
            return null;
        }
    }
}
