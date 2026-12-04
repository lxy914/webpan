package com.liuxy.webpan.share;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "share")
@Getter
@Setter
@NoArgsConstructor
public class Share {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 32)
    private String token;

    /** 被分享的虚拟路径 */
    @Column(name = "virtual_path", nullable = false, length = 1024)
    private String virtualPath;

    @Column(name = "file_name", length = 512)
    private String fileName;

    @Column(nullable = false)
    private boolean directory;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    /** 过期时间，null 表示永久有效 */
    @Column(name = "expires_at")
    private LocalDateTime expiresAt;

    /** 访问提取码，null 表示无密码 */
    @Column(name = "access_code", length = 64)
    private String accessCode;

    @Column(name = "download_count", nullable = false)
    private long downloadCount;
}
