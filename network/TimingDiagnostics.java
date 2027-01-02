package network;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;
import model.GameConfig;

/** 每個程序一次只執行一場遊戲。房主的 Client 與 Server 共用同一份診斷。 */
public final class TimingDiagnostics {
    enum Mode { OFF, SUMMARY, DETAILED }

    private static final long FRAME_NANOS = 1_000_000_000L / GameConfig.TICKS_PER_SECOND;
    // 一般的排程抖動會讓間隔略高於一幀。超過半幀的容差才標為長間隔。
    private static final long LONG_PAINT_GAP_NANOS = FRAME_NANOS + FRAME_NANOS / 2;
    private static volatile DiagnosticLog log;
    private static boolean hookInstalled;

    public enum Metric {
        UPDATE("update", FRAME_NANOS), PAINT("paint", FRAME_NANOS),
        PAINT_GAP("paint gap", LONG_PAINT_GAP_NANOS), FRAME_WAIT("frame wait", FRAME_NANOS),
        SERVER_TICK("server tick", FRAME_NANOS),
        UPDATE_LATE("update late", 25_000_000L), SERVER_LATE("server late", 25_000_000L),
        RECEIVE_GAP("snapshot receive gap", 50_000_000L),
        APPLY_GAP("snapshot apply gap", 50_000_000L),
        RECEIVE_TO_APPLY("snapshot receive-to-apply", 25_000_000L),
        SERVER_MODEL("server model update", 25_000_000L),
        CONTROLLER("controller update", 10_000_000L), CAPTURE("render snapshot capture", 10_000_000L),
        APPLY_WORK("snapshot apply work", 10_000_000L), RECEPTION("reception event", 10_000_000L),
        DECODE("udp decode", 5_000_000L), ASSET("asset load", 5_000_000L),
        BACKGROUND("paint background", 5_000_000L), COURT("paint court", 5_000_000L),
        PLAYERS("paint players", 5_000_000L), BALL("paint ball", 5_000_000L),
        EFFECTS("paint effects", 5_000_000L), HUD("paint HUD", 5_000_000L),
        OVERLAY("paint overlay", 5_000_000L);

        final String label;
        final long slowNanos;
        Metric(String label, long slowNanos) {
            this.label = label;
            this.slowNanos = slowNanos;
        }
    }

    public enum Counter {
        UPDATE_CATCH_UP, SERVER_CATCH_UP, HELLO_RETRY, CONTROL_RETRY, EVENT_RETRY, ABORT_RETRY
    }

    private TimingDiagnostics() {}

    static Mode readMode(Path file, String role) {
        boolean local = role.equals("local") || role.equals("ai");
        Mode fallback = local ? Mode.OFF : Mode.SUMMARY;
        try (var reader = Files.newBufferedReader(file)) {
            Properties settings = new Properties();
            reader.mark(1);
            if (reader.read() != '\uFEFF') reader.reset();
            settings.load(reader);
            String value = settings.getProperty(local ? "local" : "network", fallback.name());
            return Mode.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (NoSuchFileException missing) {
            return fallback;
        } catch (IOException | IllegalArgumentException | SecurityException invalid) {
            System.err.println("無法讀取診斷設定或模式無效，使用預設值 " + fallback);
            return fallback;
        }
    }

    public static void start(String role) {
        start(Path.of("").toAbsolutePath(), role);
    }

    static synchronized void start(Path root, String role) {
        if (log != null && log.isAvailable()) return;
        Mode mode = readMode(root.resolve("diagnostics.properties"), role);
        if (mode == Mode.OFF) return;
        if (!hookInstalled) {
            Runtime.getRuntime().addShutdownHook(new Thread(TimingDiagnostics::close, "haikyuu-log-shutdown"));
            hookInstalled = true;
        }
        var files = new DiagnosticFiles(root.resolve("diagnostics"), role, mode);
        log = new DiagnosticLog(files, System.err::println, new TimingStats(mode, System.nanoTime()));
    }

    public static synchronized void close() {
        DiagnosticLog current = log;
        log = null;
        if (current != null) current.close();
    }

    static TimingStats stats() {
        DiagnosticLog current = log;
        return current != null && current.isAvailable() ? current.stats : null;
    }

    public static long begin() {
        return stats() == null ? 0 : System.nanoTime();
    }

    public static long beginDetail() {
        TimingStats stats = stats();
        return stats != null && stats.detailed ? System.nanoTime() : 0;
    }

    public static void end(Metric metric, long start) {
        if (start != 0) sample(metric, System.nanoTime() - start);
    }

    public static void endAsset(String fileName, long start) {
        TimingStats stats = stats();
        if (start != 0 && stats != null) stats.asset(fileName, System.nanoTime() - start);
    }

    public static void sample(Metric metric, long nanos) {
        TimingStats stats = stats();
        if (stats != null) stats.sample(metric, nanos);
    }

    public static void count(Counter counter) {
        TimingStats stats = stats();
        if (stats != null) stats.count(counter);
    }

    public static void record(String detail) {
        DiagnosticLog current = log;
        if (current != null) current.record(detail);
    }
}
