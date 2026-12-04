package com.liuxy.webpan.upload;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface UploadSessionRepository extends JpaRepository<UploadSession, String> {

    Optional<UploadSession> findFirstByDirVirtualPathAndFileNameAndFileSizeAndCreatedAtAfterOrderByCreatedAtDesc(
            String dirVirtualPath, String fileName, long fileSize, LocalDateTime after);

    List<UploadSession> findByCreatedAtBefore(LocalDateTime time);
}
