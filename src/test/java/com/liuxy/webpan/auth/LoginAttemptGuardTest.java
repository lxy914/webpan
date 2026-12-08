package com.liuxy.webpan.auth;

import com.liuxy.webpan.config.WebpanProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoginAttemptGuardTest {

    /** auth.maxFailures = 3, auth.lockMinutes = 5 */
    private static WebpanProperties props() {
        return new WebpanProperties("./data", new WebpanProperties.Auth("admin", 3, 5), "ffmpeg",
                true, true, 600_000L, true, 720, 2000, true, 30, 4, 4096, true, 20000, 4_194_304L);
    }

    @Test
    void locksAfterMaxFailures() {
        LoginAttemptGuard guard = new LoginAttemptGuard(props());
        guard.recordFailure("1.2.3.4");
        guard.recordFailure("1.2.3.4");
        assertFalse(guard.isLocked("1.2.3.4"));
        guard.recordFailure("1.2.3.4");
        assertTrue(guard.isLocked("1.2.3.4"));
        assertTrue(guard.remainingSeconds("1.2.3.4") > 0);
    }

    @Test
    void successResetsCounter() {
        LoginAttemptGuard guard = new LoginAttemptGuard(props());
        guard.recordFailure("ip");
        guard.recordFailure("ip");
        guard.recordSuccess("ip");
        guard.recordFailure("ip");
        guard.recordFailure("ip");
        assertFalse(guard.isLocked("ip"));
        guard.recordFailure("ip");
        assertTrue(guard.isLocked("ip"));
    }

    @Test
    void differentKeysAreIndependent() {
        LoginAttemptGuard guard = new LoginAttemptGuard(props());
        guard.recordFailure("a");
        guard.recordFailure("a");
        guard.recordFailure("a");
        assertTrue(guard.isLocked("a"));
        assertFalse(guard.isLocked("b"));
        assertEquals(0, guard.remainingSeconds("b"));
    }
}
