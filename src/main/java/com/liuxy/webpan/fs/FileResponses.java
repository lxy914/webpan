package com.liuxy.webpan.fs;

import com.liuxy.webpan.common.ApiException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 文件流式响应（支持 Range 断点/拖动播放）。
 * <p>
 * 直接写入 HttpServletResponse，避免 Spring 7 对 List&lt;ResourceRegion&gt; 泛型转换器匹配问题。
 */
public final class FileResponses {

    private static final int BUFFER_SIZE = 64 * 1024;

    private FileResponses() {
    }

    public static void write(Path file, String mime, boolean inline, String rangeHeader,
                             HttpServletResponse response) {
        if (!Files.isRegularFile(file)) {
            throw ApiException.notFound("文件不存在");
        }
        MediaType mediaType;
        try {
            mediaType = MediaType.parseMediaType(mime == null ? "application/octet-stream" : mime);
        } catch (Exception e) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }
        ContentDisposition disposition = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(file.getFileName().toString(), StandardCharsets.UTF_8)
                .build();
        long length;
        try {
            length = Files.size(file);
        } catch (IOException e) {
            throw ApiException.notFound("文件不可读");
        }

        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, disposition.toString());
        response.setContentType(mediaType.toString());

        long start = 0;
        long end = length - 1;
        boolean partial = false;
        if (rangeHeader != null && !rangeHeader.isBlank()) {
            List<HttpRange> ranges;
            try {
                ranges = HttpRange.parseRanges(rangeHeader);
            } catch (IllegalArgumentException e) {
                ranges = List.of();
            }
            if (!ranges.isEmpty()) {
                try {
                    HttpRange range = ranges.get(0);
                    start = range.getRangeStart(length);
                    end = range.getRangeEnd(length);
                    if (start < 0 || start >= length || end < start) {
                        response.setStatus(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE.value());
                        response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + length);
                        return;
                    }
                    end = Math.min(end, length - 1);
                    partial = true;
                } catch (IllegalArgumentException e) {
                    response.setStatus(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE.value());
                    response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + length);
                    return;
                }
            }
        }

        long count = Math.max(0, end - start + 1);
        if (partial) {
            response.setStatus(HttpStatus.PARTIAL_CONTENT.value());
            response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + length);
        } else {
            response.setStatus(HttpStatus.OK.value());
        }
        response.setContentLengthLong(count);

        try (InputStream in = Files.newInputStream(file)) {
            in.skipNBytes(start);
            copy(in, response.getOutputStream(), count);
            response.flushBuffer();
        } catch (IOException e) {
            // 客户端中断（视频拖动、关闭页面）属于正常情况，忽略
        }
    }

    private static void copy(InputStream in, OutputStream out, long count) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        long remaining = count;
        while (remaining > 0) {
            int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (read < 0) {
                break;
            }
            out.write(buffer, 0, read);
            remaining -= read;
        }
        out.flush();
    }
}
