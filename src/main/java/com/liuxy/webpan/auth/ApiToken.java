package com.liuxy.webpan.auth;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * API 客户端令牌（移动端 / 第三方客户端）。
 * 数据库中只保存 SHA-256 哈希，明文仅在创建时返回一次。
 */
@Getter
@Setter
@NoArgsConstructor
public class ApiToken {

    private Long id;

    /** 设备名称，便于在管理端识别与撤销 */
    private String name;

    private String tokenHash;

    private LocalDateTime createdAt;

    private LocalDateTime lastUsedAt;
}
