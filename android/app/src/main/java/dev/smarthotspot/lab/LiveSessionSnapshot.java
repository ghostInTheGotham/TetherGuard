package dev.smarthotspot.lab;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable, display-only copy of one completed receiver evaluation.
 * No keys, addresses, tickets, permits or commands are exposed.
 */
public final class LiveSessionSnapshot {
    public enum Stage { WAITING, DISCOVERING, ACTIVE, GRACE, ELIGIBLE, UNAVAILABLE }
    public enum Presence { NOT_ENROLLED, ACTIVE, QUIET, UNKNOWN }

    public static final class Device {
        public final String id;
        public final Presence presence;
        public final long lastVerifiedAt, verified, sessions, ignored;

        Device(String id, Presence presence, long lastVerifiedAt,
               long verified, long sessions, long ignored) {
            this.id = id;
            this.presence = presence;
            this.lastVerifiedAt = lastVerifiedAt;
            this.verified = verified;
            this.sessions = sessions;
            this.ignored = ignored;
        }
    }

    public final Stage stage;
    public final long sampledAt, deadline, stageDeadline, unknownPackets;
    public final List<Device> devices;
    public final int enrolledCount, activeCount;

    private LiveSessionSnapshot(Stage stage, long sampledAt, long deadline, long stageDeadline,
                                long unknownPackets, List<Device> devices) {
        this.stage = stage;
        this.sampledAt = sampledAt;
        this.deadline = deadline;
        this.stageDeadline = stageDeadline;
        this.unknownPackets = unknownPackets;
        this.devices = Collections.unmodifiableList(new ArrayList<>(devices));
        int enrolled = 0, active = 0;
        for (Device device : this.devices) {
            if (device.verified > 0 && device.lastVerifiedAt >= 0) enrolled++;
            if (device.presence == Presence.ACTIVE) active++;
        }
        this.enrolledCount = enrolled;
        this.activeCount = active;
    }

    // Called only on the receiver thread, after the same evaluation as the existing status.
    static LiveSessionSnapshot capture(MultiDeviceMonitor.Engine engine, Stage stage,
                                       long now, long deadline, long stageDeadline) {
        List<Device> devices = new ArrayList<>();
        for (MultiDeviceMonitor.Tracker tracker : engine.trackers.values()) {
            Presence presence;
            if (stage == Stage.UNAVAILABLE) presence = Presence.UNKNOWN;
            else if (tracker.verified == 0 && tracker.lastSeen < 0) presence = Presence.NOT_ENROLLED;
            else if (tracker.verified <= 0 || tracker.lastSeen < 0 || tracker.lastSeen > now)
                presence = Presence.UNKNOWN;
            else if (now - tracker.lastSeen < engine.timing.silenceMs()) presence = Presence.ACTIVE;
            else presence = Presence.QUIET;
            devices.add(new Device(tracker.id, presence, tracker.lastSeen,
                    tracker.verified, tracker.sessions, tracker.ignored));
        }
        return new LiveSessionSnapshot(stage, now, deadline, stageDeadline, engine.unknown, devices);
    }

    // A stale display is not evidence. This does not participate in the recommendation gate.
    public boolean freshAt(long now) {
        return stage != Stage.UNAVAILABLE && sampledAt >= 0 && now >= sampledAt && now < deadline &&
                now - sampledAt <= MultiDeviceMonitor.ReviewGate.MAX_SAMPLE_AGE_MS;
    }

    public long remainingSeconds(long now) {
        return ceilSeconds(deadline, now);
    }

    public long stageRemainingSeconds(long now) {
        return stageDeadline < 0 ? 0 : ceilSeconds(Math.min(deadline, stageDeadline), now);
    }

    public float fractionRemaining(long now, long durationMs) {
        if (durationMs <= 0 || now >= deadline) return 0f;
        return (float) Math.min(1d, Math.max(0d, (double) (deadline - now) / durationMs));
    }

    public long secondsSinceVerified(Device device) {
        return device.lastVerifiedAt < 0 || device.lastVerifiedAt > sampledAt
                ? -1L : (sampledAt - device.lastVerifiedAt) / 1000L;
    }

    public static String formatSeconds(long seconds) {
        long safe = Math.max(0L, seconds);
        if (safe >= 3600L)
            return String.format(java.util.Locale.ROOT, "%d:%02d:%02d",
                    safe / 3600L, safe / 60L % 60L, safe % 60L);
        return String.format(java.util.Locale.ROOT, "%02d:%02d", safe / 60L, safe % 60L);
    }

    private static long ceilSeconds(long end, long now) {
        if (now >= end) return 0L;
        long ms = end - now;
        return ms / 1000L + (ms % 1000L == 0 ? 0 : 1);
    }
}
