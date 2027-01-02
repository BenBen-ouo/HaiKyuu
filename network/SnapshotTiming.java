package network;

import static network.TimingDiagnostics.Metric.*;

/** 由 TimingStats 的鎖保護，保留跨摘要區間的時間基準。序號缺口不等於丟包。 */
final class SnapshotTiming {
    private long lastReceive, lastApply;
    private long received, applied;
    private int highest = -1, lastApplied = -1;

    void received(TimingStats.Window window, int sequence, int tick, long now) {
        if (received > 0) {
            window.add(RECEIVE_GAP, now - lastReceive, sequence, tick);
            if (sequence > highest) window.sequenceGaps += (long) sequence - highest - 1;
            else if (sequence < highest) window.outOfOrder++;
            else window.repeated++;
        }
        highest = Math.max(highest, sequence);
        lastReceive = now;
        received++;
        window.received++;
    }

    void applied(TimingStats.Window window, int sequence, int tick, long arrivedAt, long now) {
        if (sequence <= lastApplied) return;
        if (applied > 0) window.add(APPLY_GAP, now - lastApply, sequence, tick);
        window.add(RECEIVE_TO_APPLY, now - arrivedAt, sequence, tick);
        lastApplied = sequence;
        lastApply = now;
        applied++;
        window.applied++;
    }

    void finish(TimingStats.Window window, long now) {
        window.totalReceived = received;
        window.totalApplied = applied;
        if (received > 0) window.receiveAge = Math.max(0, now - lastReceive);
        if (applied > 0) window.applyAge = Math.max(0, now - lastApply);
    }
}
