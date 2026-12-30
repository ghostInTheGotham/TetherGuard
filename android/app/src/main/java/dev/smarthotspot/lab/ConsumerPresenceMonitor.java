package dev.smarthotspot.lab;

/**
 * Narrow consumer interface to the established receiver. No claim, lease,
 * automatic authorization, Settings, or actuation method is exposed.
 */
final class ConsumerPresenceMonitor {
    private final MultiDeviceMonitor monitor;

    ConsumerPresenceMonitor(int minutes, DecisionMonitor.Timing timing) {
        monitor = new MultiDeviceMonitor(true, true, minutes, timing, true);
    }

    String runUntil(MultiDeviceMonitor.Clock clock, MultiDeviceMonitor.Progress progress, long deadline) {
        return monitor.runUntil(clock, progress, deadline);
    }

    MultiDeviceMonitor.ReviewTicket currentRecommendation(long now) {
        return monitor.offer(now);
    }

    void stop() { monitor.stop(); }
}
