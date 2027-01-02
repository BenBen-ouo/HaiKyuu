package network;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Locale;
import network.TimingDiagnostics.Counter;
import network.TimingDiagnostics.Metric;
import network.TimingDiagnostics.Mode;

/** 前景只更新有界數值。背景取走整個區間後才排序、計算百分位及格式化。 */
final class TimingStats {
    private static final int SAMPLE_LIMIT = 2048;
    private static final double NANOS_PER_MS = 1_000_000.0;
    private static final Counter[] COUNTERS = Counter.values();
    private final SnapshotTiming snapshots = new SnapshotTiming();
    final boolean detailed;
    private Window window;
    private long totalUpdates, totalPaints, totalServerTicks;

    TimingStats(Mode mode, long started) {
        detailed = mode == Mode.DETAILED;
        window = new Window(started);
    }

    synchronized void sample(Metric metric, long nanos) {
        window.add(metric, nanos, -1, -1);
    }

    synchronized void asset(String fileName, long nanos) {
        Samples samples = window.measurements.get(Metric.ASSET);
        if (samples == null || nanos > samples.max) window.peakAsset = fileName;
        window.add(Metric.ASSET, nanos, -1, -1);
    }

    synchronized void count(Counter counter) {
        window.counters[counter.ordinal()]++;
    }

    synchronized void received(int sequence, int tick, long now) {
        snapshots.received(window, sequence, tick, now);
    }

    synchronized void applied(int sequence, int tick, long arrivedAt, long now) {
        snapshots.applied(window, sequence, tick, arrivedAt, now);
    }

    synchronized Window take(long now) {
        Window completed = window;
        window = new Window(now);
        snapshots.finish(completed, now);
        completed.duration = Math.max(1, now - completed.started);
        totalUpdates += completed.count(Metric.UPDATE);
        totalPaints += completed.count(Metric.PAINT);
        totalServerTicks += completed.count(Metric.SERVER_TICK);
        completed.totalUpdates = totalUpdates;
        completed.totalPaints = totalPaints;
        completed.totalServerTicks = totalServerTicks;
        return completed;
    }

    static final class Window {
        private final long started;
        private final EnumMap<Metric, Samples> measurements = new EnumMap<>(Metric.class);
        private final long[] counters = new long[COUNTERS.length];
        private long duration, totalUpdates, totalPaints, totalServerTicks;
        long received, applied, sequenceGaps, outOfOrder, repeated, totalReceived, totalApplied;
        long receiveAge = -1, applyAge = -1;
        private String peakAsset;

        Window(long started) { this.started = started; }

        void add(Metric metric, long nanos, int sequence, int tick) {
            if (nanos < 0) return;
            measurements.computeIfAbsent(metric, ignored -> new Samples())
                    .add(metric, nanos, sequence, tick);
        }

        long count(Metric metric) {
            Samples samples = measurements.get(metric);
            return samples == null ? 0 : samples.count;
        }

        String format(boolean last) {
            double seconds = duration / 1_000_000_000.0;
            StringBuilder out = new StringBuilder(last ? "final" : "summary");
            out.append(" seconds=").append(decimal(seconds));
            if (totalUpdates > 0 || totalPaints > 0) {
                out.append(" TPS=").append(decimal(count(Metric.UPDATE) / seconds))
                        .append(" paintFPS=").append(decimal(count(Metric.PAINT) / seconds));
            }
            if (totalServerTicks > 0) out.append(" serverTPS=").append(decimal(count(Metric.SERVER_TICK) / seconds));
            for (Counter counter : COUNTERS) {
                long value = counters[counter.ordinal()];
                if (value > 0) out.append(' ').append(counter).append('=').append(value);
            }
            if (totalReceived > 0 || totalApplied > 0) {
                out.append("\n  snapshots received=").append(received).append(" applied=").append(applied)
                        .append(" sequenceGaps=").append(sequenceGaps).append(" outOfOrder=").append(outOfOrder)
                        .append(" repeatedHighest=").append(repeated);
                if (receiveAge >= 0) out.append(" receiveAgeMs=").append(ms(receiveAge));
                if (applyAge >= 0) out.append(" applyAgeMs=").append(ms(applyAge));
            }
            measurements.forEach((metric, samples) -> {
                samples.appendTo(out, metric);
                if (metric == Metric.ASSET) out.append(" peakAsset=").append(peakAsset);
            });
            if (last) {
                out.append("\n  totals updates=").append(totalUpdates).append(" paints=").append(totalPaints)
                        .append(" serverTicks=").append(totalServerTicks)
                        .append(" received=").append(totalReceived).append(" applied=").append(totalApplied);
            }
            return out.toString();
        }
    }

    private static final class Samples {
        // 10 秒約 600 幀。異常高頻時只限制 P95 的樣本，總數、平均與極值仍涵蓋整段。
        private final long[] recent = new long[SAMPLE_LIMIT];
        private long count, total, slow, max;
        private int peakSequence = -1, peakTick;

        void add(Metric metric, long nanos, int sequence, int tick) {
            recent[(int) (count++ % SAMPLE_LIMIT)] = nanos;
            total += nanos;
            if (nanos >= metric.slowNanos) slow++;
            if (nanos > max) {
                max = nanos;
                peakSequence = sequence;
                peakTick = tick;
            }
        }

        void appendTo(StringBuilder out, Metric metric) {
            int size = (int) Math.min(count, SAMPLE_LIMIT);
            Arrays.sort(recent, 0, size);
            out.append("\n  ").append(metric.label).append(" count=").append(count)
                    .append(" avgMs=").append(ms(total / count))
                    .append(" p95Ms=").append(ms(recent[(size * 95 - 1) / 100]))
                    .append(" maxMs=").append(ms(max)).append(" slow=").append(slow);
            if (peakSequence >= 0) out.append(" peakSequence=").append(peakSequence).append(" serverTick=").append(peakTick);
        }
    }

    private static String ms(long nanos) { return decimal(nanos / NANOS_PER_MS); }
    private static String decimal(double value) { return String.format(Locale.ROOT, "%.2f", value); }
}
