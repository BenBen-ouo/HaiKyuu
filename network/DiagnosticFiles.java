package network;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.UUID;
import java.util.regex.Pattern;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/** 每批 UTF-8 資料完整寫入一個檔案。只有背景 writer 會碰到磁碟。 */
final class DiagnosticFiles implements DiagnosticLog.Sink {
    private static final long FILE_LIMIT = 5L * 1024 * 1024;
    private static final long DIRECTORY_LIMIT = 50L * 1024 * 1024;
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final Pattern NAME = Pattern.compile(
            "timing-(host|client|server|local|ai)-\\d{8}-\\d{6}-[0-9a-f-]{36}\\.log");
    private static final String SIGNATURE = "HaiKyuu timing diagnostics, schema=3, role=";
    // 鎖定資料範圍外的一個位元組，Windows 仍可開啟紀錄閱讀。
    private static final long LOCK_POSITION = Long.MAX_VALUE - 1;
    private final Path directory;
    private final String role;
    private final byte[] header;
    private final long fileLimit, directoryLimit;
    private FileChannel current;
    private Path path;

    DiagnosticFiles(Path directory, String role, TimingDiagnostics.Mode mode) {
        this(directory, role, mode, FILE_LIMIT, DIRECTORY_LIMIT);
    }

    DiagnosticFiles(Path directory, String role, TimingDiagnostics.Mode mode, long fileLimit, long directoryLimit) {
        this.directory = directory;
        this.role = role;
        this.fileLimit = fileLimit;
        this.directoryLimit = directoryLimit;
        header = (SIGNATURE + role + ", mode=" + mode + ", app=" + model.AppVersion.LABEL
                + ", java=" + Runtime.version() + ", processors=" + Runtime.getRuntime().availableProcessors()
                + ", maxHeapMiB=" + Runtime.getRuntime().maxMemory() / (1024 * 1024) + "\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public void write(String block) throws IOException {
        byte[] bytes = (block + "\n").getBytes(StandardCharsets.UTF_8);
        if (header.length + bytes.length > fileLimit) throw new IOException("Oversized diagnostics block");
        if (current == null) Files.createDirectories(directory);
        BasicFileAttributes attrs = Files.readAttributes(directory, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attrs.isDirectory() || attrs.isOther() || attrs.isSymbolicLink()) {
            throw new IOException("Unsafe diagnostics directory");
        }
        // 多個遊戲程序可以共用工作目錄。容量檢查與寫入必須一起序列化。
        try (var guard = FileChannel.open(directory.resolve(".timing.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             var lock = guard.lock()) {
            if (!lock.isValid()) throw new IOException("Missing diagnostics lock");
            if (current != null && current.size() + bytes.length > fileLimit) close();
            makeRoom(bytes.length + (current == null ? header.length : 0));
            if (current == null) {
                path = directory.resolve("timing-" + role + "-" + STAMP.format(LocalDateTime.now())
                        + "-" + UUID.randomUUID() + ".log");
                current = FileChannel.open(path, CREATE_NEW, WRITE, NOFOLLOW_LINKS);
                current.lock(LOCK_POSITION, 1, false);
                append(header);
            }
            append(bytes);
        }
    }

    private void append(byte[] data) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(data);
        while (buffer.hasRemaining()) current.write(buffer);
    }

    private record Candidate(Path file, String role, long size, long modified) {}

    private void makeRoom(long required) throws IOException {
        ArrayList<Candidate> candidates = new ArrayList<>();
        long total = required;
        try (var files = Files.newDirectoryStream(directory, "timing-*.log")) {
            for (Path file : files) {
                var match = NAME.matcher(file.getFileName().toString());
                if (!match.matches()) continue;
                var attrs = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
                if (!attrs.isRegularFile() || attrs.isOther() || attrs.isSymbolicLink()) continue;
                if (file.equals(path)) {
                    total += current.size();
                } else {
                    total += attrs.size();
                    candidates.add(new Candidate(file, match.group(1), attrs.size(), attrs.lastModifiedTime().toMillis()));
                }
            }
        } catch (DirectoryIteratorException failure) {
            throw failure.getCause();
        }
        if (total <= directoryLimit) return;
        candidates.sort(Comparator.comparingLong(Candidate::modified));
        // 平時僅查目錄中繼資料，容量不足才讀取檔頭，排除碰巧同名的檔案。
        for (Candidate candidate : candidates) {
            if (!hasHeader(candidate.file(), candidate.role())) total -= candidate.size();
        }
        if (total <= directoryLimit) return;
        for (Candidate candidate : candidates) {
            if (!hasHeader(candidate.file(), candidate.role())) continue;
            try (var channel = FileChannel.open(candidate.file(), WRITE, NOFOLLOW_LINKS);
                 var lock = channel.tryLock(LOCK_POSITION, 1, false)) {
                if (lock == null) continue;
            } catch (OverlappingFileLockException active) {
                continue;
            }
            // 新檔一律 CREATE_NEW，舊檔永不重開追加；目錄鎖仍在。
            Files.delete(candidate.file());
            total -= candidate.size();
            if (total <= directoryLimit) return;
        }
        throw new IOException("No space for active diagnostics");
    }

    private static boolean hasHeader(Path file, String role) throws IOException {
        byte[] expected = (SIGNATURE + role + ", mode=").getBytes(StandardCharsets.UTF_8);
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            return java.util.Arrays.equals(input.readNBytes(expected.length), expected);
        }
    }

    @Override
    public void close() throws IOException {
        if (current != null) {
            current.close();
            current = null;
            path = null;
        }
    }
}
