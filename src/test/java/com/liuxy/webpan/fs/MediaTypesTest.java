package com.liuxy.webpan.fs;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MediaTypesTest {

    @Test
    void kindRecognizesImagesCaseInsensitively() {
        assertEquals("image", MediaTypes.kind("photo.JPG"));
        assertEquals("image", MediaTypes.kind("a.webp"));
        assertEquals("image", MediaTypes.kind("a.heic"));
    }

    @Test
    void kindRecognizesVideoAndAudio() {
        assertEquals("video", MediaTypes.kind("clip.mp4"));
        assertEquals("audio", MediaTypes.kind("song.flac"));
    }

    @Test
    void kindReturnsNullForOtherFiles() {
        assertNull(MediaTypes.kind("doc.pdf"));
        assertNull(MediaTypes.kind("archive.zip"));
        assertNull(MediaTypes.kind("noext"));
    }

    @Test
    void mimeFallsBackToOctetStream() {
        assertEquals("image/jpeg", MediaTypes.mime("a.jpg"));
        assertEquals("audio/mpeg", MediaTypes.mime("a.mp3"));
        assertEquals("application/octet-stream", MediaTypes.mime("a.unknown"));
    }
}
