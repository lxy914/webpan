package com.liuxy.webpan.auth;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/**
 * API 令牌：密码换取长期令牌（Bearer），支持多设备与撤销。
 * 令牌明文不落库，只保存 SHA-256 哈希。
 */
@Service
public class TokenService {

    private static final SecureRandom RANDOM = new SecureRandom();
    /** lastUsedAt 更新节流，避免每个请求都写库（SQLite 单写者） */
    private static final Duration TOUCH_INTERVAL = Duration.ofMinutes(10);

    private final ApiTokenRepository repository;

    public TokenService(ApiTokenRepository repository) {
        this.repository = repository;
    }

    public record TokenDto(Long id, String name, LocalDateTime createdAt, LocalDateTime lastUsedAt) {
    }

    public record CreatedToken(String token, TokenDto info) {
    }

    public CreatedToken create(String deviceName) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        ApiToken entity = new ApiToken();
        entity.setName(deviceName == null || deviceName.isBlank() ? "api-client" : deviceName.trim());
        entity.setTokenHash(hashToken(token));
        entity.setCreatedAt(LocalDateTime.now());
        repository.save(entity);
        return new CreatedToken(token, toDto(entity));
    }

    /** 校验 Bearer 令牌；成功返回 true，并节流更新最后使用时间 */
    public boolean authenticate(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        ApiToken entity = repository.findByTokenHash(hashToken(token)).orElse(null);
        if (entity == null) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime last = entity.getLastUsedAt();
        if (last == null || last.isBefore(now.minus(TOUCH_INTERVAL))) {
            entity.setLastUsedAt(now);
            repository.save(entity);
        }
        return true;
    }

    public List<TokenDto> list() {
        return repository.findAllByOrderByCreatedAtDesc().stream().map(this::toDto).toList();
    }

    public void delete(long id) {
        repository.deleteById(id);
    }

    public static String hashToken(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private TokenDto toDto(ApiToken entity) {
        return new TokenDto(entity.getId(), entity.getName(), entity.getCreatedAt(), entity.getLastUsedAt());
    }
}
