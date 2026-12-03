package com.example.agent.ai;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class BrowserHistoryReader {
    private static final long CHROME_EPOCH_MICROS = 11_644_473_600_000_000L;

    public List<Visit> readRecent(Path userDataRoot, long afterEpochMillis) {
        if (userDataRoot == null || !Files.isDirectory(userDataRoot)) return List.of();
        List<Path> databases = new ArrayList<>();
        Path defaultDb = userDataRoot.resolve("Default/History");
        if (Files.isRegularFile(defaultDb)) databases.add(defaultDb);
        try (var profiles = Files.list(userDataRoot)) {
            profiles.filter(Files::isDirectory)
                    .filter(path -> path.getFileName().toString().startsWith("Profile "))
                    .map(path -> path.resolve("History"))
                    .filter(Files::isRegularFile)
                    .forEach(databases::add);
        } catch (Exception ignored) { }
        List<Visit> visits = new ArrayList<>();
        for (Path database : databases) {
            Path snapshot = null;
            try {
                snapshot = Files.createTempFile("pcagent-history-", ".db");
                Files.copy(database, snapshot, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                for (String suffix : List.of("-wal", "-shm")) {
                    Path sourceSidecar = database.resolveSibling(database.getFileName() + suffix);
                    if (Files.isRegularFile(sourceSidecar)) {
                        Files.copy(sourceSidecar, Path.of(snapshot + suffix),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                }
                try (var connection = DriverManager.getConnection("jdbc:sqlite:" + snapshot);
                     var statement = connection.createStatement();
                     ResultSet rows = statement.executeQuery("SELECT url, last_visit_time FROM urls WHERE last_visit_time > "
                             + (afterEpochMillis * 1000L + CHROME_EPOCH_MICROS) + " ORDER BY last_visit_time")) {
                    while (rows.next()) {
                        long millis = (rows.getLong("last_visit_time") - CHROME_EPOCH_MICROS) / 1000L;
                        visits.add(new Visit(rows.getString("url"), millis));
                    }
                }
            } catch (Exception ignored) {
                // A profile may be locked or unavailable; keep other profiles readable.
            } finally {
                if (snapshot != null) {
                    try { Files.deleteIfExists(Path.of(snapshot + "-wal")); } catch (Exception ignored) { }
                    try { Files.deleteIfExists(Path.of(snapshot + "-shm")); } catch (Exception ignored) { }
                    try { Files.deleteIfExists(snapshot); } catch (Exception ignored) { }
                }
            }
        }
        visits.sort(Comparator.comparingLong(Visit::visitedAtEpochMillis));
        return visits;
    }

    public record Visit(String url, long visitedAtEpochMillis) { }
}
