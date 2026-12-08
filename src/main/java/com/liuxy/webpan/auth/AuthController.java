package com.liuxy.webpan.auth;

import com.liuxy.webpan.config.WebpanProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final int SESSION_TTL_SECONDS = 7 * 24 * 3600;

    private final WebpanProperties props;
    private final LoginAttemptGuard attemptGuard;
    private final TokenService tokenService;
    private final AuthInterceptor authInterceptor;

    public AuthController(WebpanProperties props, LoginAttemptGuard attemptGuard,
                          TokenService tokenService, AuthInterceptor authInterceptor) {
        this.props = props;
        this.attemptGuard = attemptGuard;
        this.tokenService = tokenService;
        this.authInterceptor = authInterceptor;
    }

    public record LoginRequest(String password) {
    }

    /** 换取 API 令牌（移动端 / 第三方客户端），deviceName 用于管理端识别 */
    public record TokenRequest(String password, String deviceName) {
    }

    public record TokenResponse(String token, Long id, String name, LocalDateTime createdAt) {
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, String>> login(@RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        String key = clientKey(httpRequest);
        if (attemptGuard.isLocked(key)) {
            long seconds = attemptGuard.remainingSeconds(key);
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("message", "尝试次数过多，请 " + seconds + " 秒后再试"));
        }
        if (!passwordMatches(request.password())) {
            attemptGuard.recordFailure(key);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", "密码错误"));
        }
        attemptGuard.recordSuccess(key);
        HttpSession session = httpRequest.getSession(true);
        session.setAttribute(AuthInterceptor.SESSION_KEY, Boolean.TRUE);
        session.setMaxInactiveInterval(SESSION_TTL_SECONDS);
        return ResponseEntity.ok(Map.of("message", "登录成功"));
    }

    /** 用密码换取长期 Bearer 令牌，响应中的 token 明文只返回这一次 */
    @PostMapping("/token")
    public ResponseEntity<?> issueToken(@RequestBody TokenRequest request, HttpServletRequest httpRequest) {
        String key = clientKey(httpRequest);
        if (attemptGuard.isLocked(key)) {
            long seconds = attemptGuard.remainingSeconds(key);
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("message", "尝试次数过多，请 " + seconds + " 秒后再试"));
        }
        if (!passwordMatches(request.password())) {
            attemptGuard.recordFailure(key);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", "密码错误"));
        }
        attemptGuard.recordSuccess(key);
        TokenService.CreatedToken created = tokenService.create(request.deviceName());
        return ResponseEntity.ok(new TokenResponse(created.token(), created.info().id(),
                created.info().name(), created.info().createdAt()));
    }

    /** 当前账号下的令牌列表（不含明文） */
    @GetMapping("/tokens")
    public List<TokenService.TokenDto> tokens() {
        return tokenService.list();
    }

    /** 撤销令牌（设备丢失或不再使用） */
    @DeleteMapping("/tokens/{id}")
    public ResponseEntity<Void> revokeToken(@PathVariable long id) {
        tokenService.delete(id);
        return ResponseEntity.noContent().build();
    }

    private boolean passwordMatches(String input) {
        return MessageDigest.isEqual(
                (input == null ? "" : input).getBytes(StandardCharsets.UTF_8),
                props.auth().password().getBytes(StandardCharsets.UTF_8));
    }

    private static String clientKey(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        return request.getRemoteAddr();
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest httpRequest) {
        HttpSession session = httpRequest.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public Map<String, Boolean> me(HttpServletRequest httpRequest) {
        return Map.of("authenticated", authInterceptor.isAuthenticated(httpRequest));
    }
}
