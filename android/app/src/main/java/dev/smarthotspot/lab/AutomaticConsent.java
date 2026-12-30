package dev.smarthotspot.lab;

/** Main-thread only. Explicit one-run automatic consent, never persisted. */
public final class AutomaticConsent {
    // Legacy 12.5B and the default hybrid test stay at five minutes.
    public static final int DEFAULT_MINUTES = 5;
    public static final long WINDOW_MS = 300_000L;
    public static final int MIN_MINUTES = 1;
    public static final int MAX_MINUTES = 24 * 60;

    public static boolean supportedMinutes(int minutes) {
        return minutes >= MIN_MINUTES && minutes <= MAX_MINUTES;
    }

    /** Strict free-text validation, used by the idle duration selection dialog. */
    public static int parseCustomMinutes(String input) {
        if (input == null) return -1;
        String trimmed = input.trim();
        if (trimmed.isEmpty() || trimmed.length() > 4) return -1;
        int value = 0;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < '0' || c > '9') return -1;
            value = value * 10 + c - '0';
        }
        return supportedMinutes(value) ? value : -1;
    }

    /** Human-readable selection and consent labels, with meaningful hour units. */
    public static String durationLabel(int minutes) {
        if (!supportedMinutes(minutes)) throw new IllegalArgumentException("Unsupported session duration");
        if (minutes == 1) return "1 minute";
        if (minutes <= 60) return minutes + " minutes";
        int hours = minutes / 60, remainder = minutes % 60;
        return minutes + " minutes (" + hours + " h" +
                (remainder == 0 ? "" : " " + remainder + " min") + ")";
    }

    /** Countdown only: use hours for long windows, retain m:ss for short ones. */
    public static String remainingLabel(long seconds) {
        if (seconds < 0 || seconds > MAX_MINUTES * 60L)
            throw new IllegalArgumentException("Invalid remaining duration");
        long minutes = seconds / 60;
        long remainder = seconds % 60;
        String ss = (remainder < 10 ? "0" : "") + remainder;
        if (minutes < 60) return minutes + ":" + ss;
        long mm = minutes % 60;
        return (minutes / 60) + ":" + (mm < 10 ? "0" : "") + mm + ":" + ss;
    }

    /** Shared absolute-bound calculation for both independent hybrid guards. */
    static long deadlineFor(long now, int minutes) {
        if (!supportedMinutes(minutes)) throw new IllegalArgumentException("Unsupported session duration");
        long duration = minutes * 60_000L;
        if (now < 0 || now > Long.MAX_VALUE - duration)
            throw new IllegalArgumentException("Invalid monotonic start time");
        return now + duration;
    }
    private final long startedAt;
    private final long deadline;
    private boolean claimed;
    private boolean revoked;

    public AutomaticConsent(long now) {
        this(now, DEFAULT_MINUTES);
    }

    /** An explicitly authorized hybrid duration. Older callers use the default constructor. */
    public AutomaticConsent(long now, int minutes) {
        startedAt = now;
        deadline = deadlineFor(now, minutes);
    }

    public long deadline() { return deadline; }
    private boolean inWindow(long now) { return now >= startedAt && now < deadline; }
    public boolean valid(long now) { return !claimed && !revoked && inWindow(now); }

    /** Consumes the one authorization for handoff. Not a click by itself. */
    public boolean consume(long now, boolean ready, boolean liveRecommendation) {
        if (!valid(now) || !ready || !liveRecommendation) return false;
        claimed = true;
        return true;
    }

    /** The claimed run remains revocable up to the existing one-click boundary. */
    public boolean handoffValid(long now) { return claimed && !revoked && inWindow(now); }
    public void revoke() { revoked = true; }
}
