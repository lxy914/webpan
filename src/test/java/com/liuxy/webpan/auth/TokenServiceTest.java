package com.liuxy.webpan.auth;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class TokenServiceTest {

    @Test
    void hashIsStableSha256Hex() {
        String hash = TokenService.hashToken("abc");
        assertEquals(64, hash.length());
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hash);
        assertEquals(hash, TokenService.hashToken("abc"));
        assertNotEquals(hash, TokenService.hashToken("abd"));
    }
}
