package org.lazy.oss.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class FileTypeUtilsTest {

    @Test
    void mapsVideoAndAudioPreviewTypes() {
        assertEquals("video/mp4", FileTypeUtils.mimeTypeOf("clip.mp4"));
        assertEquals("video/mp4", FileTypeUtils.mimeTypeOf("clip.m4v"));
        assertEquals("video/webm", FileTypeUtils.mimeTypeOf("clip.webm"));
        assertEquals("audio/mpeg", FileTypeUtils.mimeTypeOf("song.mp3"));
        assertEquals("audio/flac", FileTypeUtils.mimeTypeOf("song.flac"));
        assertEquals("audio/ogg", FileTypeUtils.mimeTypeOf("song.opus"));
        assertEquals("audio/mp4", FileTypeUtils.mimeTypeOf("song.m4a"));
        assertEquals("video", FileTypeUtils.fileTypeOf("clip.mkv"));
        assertEquals("audio", FileTypeUtils.fileTypeOf("song.flac"));
        assertNull(FileTypeUtils.mimeTypeOf("archive.zip"));
    }
}
