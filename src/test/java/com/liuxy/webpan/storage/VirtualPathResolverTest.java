package com.liuxy.webpan.storage;

import com.liuxy.webpan.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VirtualPathResolverTest {

    @Test
    void normalizeAddsLeadingSlash() {
        assertEquals("/a/b", VirtualPathResolver.normalize("a/b"));
    }

    @Test
    void normalizeCollapsesSeparatorsAndTrailingSlash() {
        assertEquals("/a/b", VirtualPathResolver.normalize("//a///b/"));
        assertEquals("/a/b", VirtualPathResolver.normalize("\\a\\b\\"));
    }

    @Test
    void normalizeEmptyToRoot() {
        assertEquals("/", VirtualPathResolver.normalize(null));
        assertEquals("/", VirtualPathResolver.normalize(""));
        assertEquals("/", VirtualPathResolver.normalize("  "));
    }

    @Test
    void normalizeDropsCurrentDirSegments() {
        assertEquals("/a/b", VirtualPathResolver.normalize("/a/./b"));
    }

    @Test
    void normalizeRejectsParentDir() {
        assertThrows(ApiException.class, () -> VirtualPathResolver.normalize("/a/../b"));
        assertThrows(ApiException.class, () -> VirtualPathResolver.normalize(".."));
    }

    @Test
    void joinBuildsChildPath() {
        assertEquals("/a", VirtualPathResolver.join("/", "a"));
        assertEquals("/a/b", VirtualPathResolver.join("/a", "b"));
        assertEquals("/a/b (1).txt", VirtualPathResolver.join("/a", "b (1).txt"));
    }

    @Test
    void prefixMatchingIsSegmentAware() {
        assertTrue(VirtualPathResolver.isPrefixOrEqual("/media", "/media"));
        assertTrue(VirtualPathResolver.isPrefixOrEqual("/media", "/media/photo.jpg"));
        assertFalse(VirtualPathResolver.isPrefixOrEqual("/media", "/media2/photo.jpg"));
    }
}
