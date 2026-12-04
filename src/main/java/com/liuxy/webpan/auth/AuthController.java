package com.liuxy.webpan.auth;

import com.liuxy.webpan.config.WebpanProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final int SESSION_TTL_SECONDS = 7 * 24 * 3600;

    private final WebpanProperties props;

    public AuthController(WebpanProperties props) {
        this.props = props;
    }

    public record LoginRequest(String password) {
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, String>> login(@RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        String input = request.password() == null ? "" : request.password();
        boolean ok = MessageDigest.isEqual(
                input.getBytes(StandardCharsets.UTF_8),
                props.authPassword().getBytes(StandardCharsets.UTF_8));
        if (!ok) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", "密码错误"));
        }
        HttpSession session = httpRequest.getSession(true);
        session.setAttribute(AuthInterceptor.SESSION_KEY, Boolean.TRUE);
        session.setMaxInactiveInterval(SESSION_TTL_SECONDS);
        return ResponseEntity.ok(Map.of("message", "登录成功"));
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
        return Map.of("authenticated", AuthInterceptor.isAuthenticated(httpRequest));
    }
}
