package com.example.agent.classroom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 로그인한 학생 화면을 한 장 받아 온다. 에이전트는 SYSTEM이라 학생 화면을 직접 찍을 수 없으므로
 * 학생 세션의 화면 스크립트에 요청 파일을 남기고, 스크립트가 저장한 JPEG를 읽어 온 뒤 지운다.
 */
public class DesktopCapture {
    private static final Logger log = LoggerFactory.getLogger(DesktopCapture.class);
    static final int MAX_BYTES = 1_500_000;
    static final Duration WAIT = Duration.ofSeconds(5);

    private final Path folder;
    private final Supplier<String> ids;
    private final Runnable startUi;

    public DesktopCapture() {
        this(Path.of(System.getenv().getOrDefault("ProgramData", "C:\\ProgramData"), "PCAgent", "capture"),
                () -> UUID.randomUUID().toString(), InteractiveFiles::startUi);
    }

    DesktopCapture(Path folder, Supplier<String> ids, Runnable startUi) {
        this.folder = folder;
        this.ids = ids;
        this.startUi = startUi;
    }

    public Optional<byte[]> capture() {
        String id = ids.get();
        Path image = folder.resolve(id + ".jpg");
        try {
            InteractiveFiles.prepareCaptureFolder(folder);
            Files.writeString(folder.resolve("request.txt"), id);
            startUi.run();
            long deadline = System.nanoTime() + WAIT.toNanos();
            while (System.nanoTime() < deadline) {
                if (Files.isRegularFile(image)) {
                    // 스크립트는 임시 파일에 다 쓴 뒤 이름을 바꾸므로, 보이면 다 쓴 파일이다.
                    long size = Files.size(image);
                    if (size <= 0 || size > MAX_BYTES) return Optional.empty();
                    byte[] data = Files.readAllBytes(image);
                    return isJpeg(data) ? Optional.of(data) : Optional.empty();
                }
                Thread.sleep(200);
            }
            log.info("학생 화면을 받지 못했습니다. 로그인한 사용자가 없거나 화면 스크립트가 꺼져 있습니다.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("학생 화면을 받지 못했습니다: {}", e.getMessage());
        } finally {
            try {
                Files.deleteIfExists(image);
                Files.deleteIfExists(folder.resolve("request.txt"));
            } catch (Exception ignored) {
                // 다음 요청 때 덮어쓴다.
            }
        }
        return Optional.empty();
    }

    static boolean isJpeg(byte[] data) {
        return data != null && data.length > 3 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8
                && (data[2] & 0xFF) == 0xFF;
    }
}
