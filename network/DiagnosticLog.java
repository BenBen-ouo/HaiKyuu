package network;

import java.io.Closeable;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 只有低頻重要事件進入佇列。寫入、輪替和週期摘要都由同一個背景執行緒負責。 */
final class DiagnosticLog implements AutoCloseable {
    interface Sink extends Closeable {
        void write(String block) throws IOException;
    }

    private static final int MAX_PENDING_EVENTS = 128;
    private static final long SUMMARY_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final long CLOSE_MILLIS = 2000;
    private final ArrayDeque<String> events = new ArrayDeque<>();
    private final Thread worker;
    private final Consumer<String> report;
    private volatile boolean available = true;
    private long dropped;
    final TimingStats stats;

    DiagnosticLog(Sink sink, Consumer<String> report, TimingStats stats) {
        this.stats = stats;
        this.report = report;
        worker = new Thread(() -> writeLoop(sink), "haikyuu-timing-log");
        worker.setDaemon(true);
        worker.start();
    }

    synchronized void record(String event) {
        if (!available) return;
        if (events.size() >= MAX_PENDING_EVENTS) {
            dropped++;
            return;
        }
        events.addLast(LocalDateTime.now() + " " + event);
        notifyAll();
    }

    boolean isAvailable() { return available; }

    private void writeLoop(Sink sink) {
        long deadline = System.nanoTime() + SUMMARY_NANOS;
        try (sink) {
            sink.write(LocalDateTime.now() + " started");
            while (true) {
                StringBuilder batch = new StringBuilder();
                boolean last;
                synchronized (this) {
                    long remaining;
                    while (available && events.isEmpty() && (remaining = deadline - System.nanoTime()) > 0) {
                        TimeUnit.NANOSECONDS.timedWait(this, remaining);
                    }
                    last = !available;
                    while (!events.isEmpty()) batch.append(events.removeFirst()).append('\n');
                    if (dropped > 0) {
                        batch.append("droppedEvents=").append(dropped).append('\n');
                        dropped = 0;
                    }
                }
                long now = System.nanoTime();
                if (last || now - deadline >= 0) {
                    batch.append(LocalDateTime.now()).append(' ').append(stats.take(now).format(last));
                    deadline = now + SUMMARY_NANOS;
                }
                if (!batch.isEmpty()) sink.write(batch.toString().stripTrailing());
                if (last) return;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | SecurityException failure) {
            report.accept("診斷寫入失敗，已停用記錄 (" + failure.getClass().getSimpleName() + ")");
        } finally {
            synchronized (this) {
                available = false;
                events.clear();
            }
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            available = false;
            notifyAll();
        }
        try {
            worker.join(CLOSE_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        if (worker.isAlive()) {
            worker.interrupt();
            report.accept("診斷關閉逾時，最後一段紀錄可能不完整");
        }
    }
}
