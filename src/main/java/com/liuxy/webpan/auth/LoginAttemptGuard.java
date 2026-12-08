package com.liuxy.webpan.auth;

import com.liuxy.webpan.config.WebpanProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录失败限流：同一来源 IP 连续失败 N 次后锁定一段时间。
 */
@Component
public class LoginAttemptGuard {

    private final WebpanProperties props;
    private final ConcurrentHashMap<String, Attempt> attempts = new ConcurrentHashMap<>();

    public LoginAttemptGuard(WebpanProperties props) {
        this.props = props;
    }

    private record Attempt(int count, LocalDateTime lockedUntil) {
    }

    public boolean isLocked(String key) {
        Attempt attempt = attempts.get(key);
        return attempt != null && attempt.lockedUntil() != null
                && attempt.lockedUntil().isAfter(LocalDateTime.now());
    }

    public long remainingSeconds(String key) {
        Attempt attempt = attempts.get(key);
        if (attempt == null || attempt.lockedUntil() == null) {
            return 0;
        }
        long seconds = Duration.between(LocalDateTime.now(), attempt.lockedUntil()).getSeconds();
        return Math.max(0, seconds);
    }

    public void recordFailure(String key) {
        WebpanProperties.Auth auth = props.auth();
        attempts.compute(key, (k, old) -> {
            int count = (old == null ? 0 : old.count()) + 1;
            if (count >= auth.maxFailures()) {
                return new Attempt(0, LocalDateTime.now().plusMinutes(auth.lockMinutes()));
            }
            return new Attempt(count, null);
        });
    }

    public void recordSuccess(String key) {
        attempts.remove(key);
    }
}
