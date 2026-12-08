package com.liuxy.webpan.share;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
public class Share {

    private Long id;

    private String token;

    /** 被分享的虚拟路径 */
    private String virtualPath;

    private String fileName;

    private boolean directory;

    private LocalDateTime createdAt = LocalDateTime.now();

    /** 过期时间，null 表示永久有效 */
    private LocalDateTime expiresAt;

    /** 访问提取码，null 表示无密码 */
    private String accessCode;

    private long downloadCount;
}
