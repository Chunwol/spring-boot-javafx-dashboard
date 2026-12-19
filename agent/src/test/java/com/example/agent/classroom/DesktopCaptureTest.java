package com.example.agent.classroom;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopCaptureTest {

    @Test
    void readsTheImageTheSessionScriptSavedAndCleansUp(@TempDir Path folder) {
        byte[] jpeg = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 9 };
        DesktopCapture capture = new DesktopCapture(folder, () -> "req-1", () -> {
            try {
                assertTrue(Files.readString(folder.resolve("request.txt")).contains("req-1"));
                Files.write(folder.resolve("req-1.jpg"), jpeg);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        assertArrayEquals(jpeg, capture.capture().orElseThrow());
        assertFalse(Files.exists(folder.resolve("req-1.jpg")));
        assertFalse(Files.exists(folder.resolve("request.txt")));
    }

    @Test
    void ignoresFilesThatAreNotJpeg(@TempDir Path folder) {
        DesktopCapture capture = new DesktopCapture(folder, () -> "req-2", () -> {
            try {
                Files.writeString(folder.resolve("req-2.jpg"), "<script>");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        assertTrue(capture.capture().isEmpty());
    }
}
