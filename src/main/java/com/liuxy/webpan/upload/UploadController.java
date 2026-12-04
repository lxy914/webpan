package com.liuxy.webpan.upload;

import com.liuxy.webpan.fs.FileService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

/**
 * 分块上传接口：
 * 1. POST /init 创建/恢复会话
 * 2. POST /chunk?uploadId=&index= 逐块上传（原始二进制 body）
 * 3. POST /complete?uploadId= 合并落盘
 */
@RestController
@RequestMapping("/api/upload")
public class UploadController {

    private final UploadService uploadService;

    public UploadController(UploadService uploadService) {
        this.uploadService = uploadService;
    }

    @PostMapping("/init")
    public UploadService.InitResponse init(@RequestBody UploadService.InitRequest request) {
        return uploadService.init(request);
    }

    @PostMapping("/chunk")
    public ResponseEntity<Void> chunk(@RequestParam String uploadId,
                                      @RequestParam int index,
                                      HttpServletRequest request) throws IOException {
        try (var input = request.getInputStream()) {
            uploadService.saveChunk(uploadId, index, input);
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/complete")
    public FileService.FileEntry complete(@RequestParam String uploadId) {
        return uploadService.complete(uploadId);
    }

    @DeleteMapping("/{uploadId}")
    public ResponseEntity<Void> cancel(@PathVariable String uploadId) {
        uploadService.cancel(uploadId);
        return ResponseEntity.noContent().build();
    }
}
