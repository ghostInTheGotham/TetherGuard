package dev.smarthotspot.lab;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyStore;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.SecretKey;

/** Decision receiver only. No tethering-control API is called. */
public final class DecisionMonitor {
    private static final String LAPTOP = "laptop01";
    private volatile boolean cancelled;
    private volatile boolean manualHold;
    private volatile DatagramSocket socket;
    private final RecommendationGate gate = new RecommendationGate();
    private final Timing timing;

    /** Immutable decision thresholds; transport/session security timeouts are separate. */
    public static final class Timing {
        public static final int DEFAULT_SILENCE_SECONDS = 10;
        public static final int DEFAULT_GRACE_SECONDS = 20;
        public static final Timing DEFAULT = new Timing(DEFAULT_SILENCE_SECONDS, DEFAULT_GRACE_SECONDS);
        private final int silenceSeconds, graceSeconds;

        public Timing(int silenceSeconds, int graceSeconds) {
            if (!supportsSilence(silenceSeconds) || !supportsGrace(graceSeconds))
                throw new IllegalArgumentException("Unsupported decision timing");
            this.silenceSeconds = silenceSeconds;
            this.graceSeconds = graceSeconds;
        }
        public static boolean supportsSilence(int s) { return s == 10 || s == 20 || s == 30 || s == 60; }
        public static boolean supportsGrace(int s) { return s == 20 || s == 30 || s == 60 || s == 120; }
        public int silenceSeconds() { return silenceSeconds; }
        public int graceSeconds() { return graceSeconds; }
        public int totalSeconds() { return silenceSeconds + graceSeconds; }
        public long silenceMs() { return silenceSeconds * 1000L; }
        public long graceMs() { return graceSeconds * 1000L; }
        public long totalMs() { return silenceMs() + graceMs(); }
        public boolean isDefault() {
            return silenceSeconds == DEFAULT_SILENCE_SECONDS && graceSeconds == DEFAULT_GRACE_SECONDS;
        }
    }

    public DecisionMonitor() { this(Timing.DEFAULT); }
    private DecisionMonitor(Timing timing) {
        if (timing == null) throw new IllegalArgumentException("Missing decision timing");
        this.timing = timing;
    }

    public void holdUntilStop() {
        manualHold = true;
        gate.invalidate();
    }

    public void stop() {
        cancelled = true;
        gate.invalidate();
        DatagramSocket open = socket;
        if (open != null) open.close();
    }

    // One claim per receiver run. An invalidated or overdue lease never
    // becomes usable again after a later recommendation.
    static final class RecommendationGate {
        static final long MAX_SAMPLE_AGE_MS = 1500;
        private boolean recommended;
        private long sampledAt = -1;
        private long epoch;
        private boolean claimed;

        synchronized void publish(boolean value, long now) {
            if (recommended && (!value || now < sampledAt ||
                    now - sampledAt > MAX_SAMPLE_AGE_MS)) epoch++;
            recommended = value;
            sampledAt = now;
        }

        synchronized void invalidate() {
            recommended = false;
            sampledAt = -1;
            epoch++;
        }

        private boolean fresh(long now) {
            return recommended && sampledAt >= 0 && now >= sampledAt &&
                    now - sampledAt <= MAX_SAMPLE_AGE_MS;
        }

        synchronized boolean canOffer(long now) {
            return !claimed && fresh(now);
        }

        synchronized long claim(long now) {
            return claimExact(epoch, now);
        }

        // A review opened for a prior absence cannot authorize a later absence.
        synchronized long offerToken(long now) {
            return canOffer(now) ? epoch : -1;
        }

        synchronized long claimExact(long expected, long now) {
            if (expected != epoch || !canOffer(now)) return -1;
            claimed = true;
            return epoch;
        }

        synchronized boolean valid(long token, long now) {
            return token >= 0 && claimed && token == epoch && fresh(now);
        }
    }

    public boolean canOfferShutdown(long nowMs) {
        return !cancelled && !manualHold && gate.canOffer(nowMs);
    }

    public ShutdownLease claimShutdownLease(long nowMs) {
        if (cancelled || manualHold) return null;
        long token = gate.claim(nowMs);
        return token < 0 ? null : new ShutdownLease(this, token, Long.MAX_VALUE);
    }

    // Closing a lease ends the originating receiver.
    // Eligibility is not authorization to click.
    public static final class ShutdownLease implements AutoCloseable {
        private final DecisionMonitor owner;
        private final long token;
        private final long expiresAt;
        private final MultiDeviceMonitor.ShutdownPermit multiPermit;

        private ShutdownLease(DecisionMonitor owner, long token, long expiresAt) {
            this.owner = owner;
            this.token = token;
            this.expiresAt = expiresAt;
            this.multiPermit = null;
        }

        // Retain the existing service-facing lease type. Only a privately constructed
        // multi-device permit (created after an exact one-use claim) can enter this path.
        private ShutdownLease(MultiDeviceMonitor.ShutdownPermit permit) {
            this.owner = null;
            this.token = -1;
            this.expiresAt = -1;
            this.multiPermit = permit;
        }

        static ShutdownLease fromMultiDevice(MultiDeviceMonitor.ShutdownPermit permit) {
            if (permit == null) throw new IllegalArgumentException("Missing multi-device permit");
            return new ShutdownLease(permit);
        }

        public boolean isValid(long nowMs) {
            if (multiPermit != null) return multiPermit.isValid(nowMs);
            return nowMs < expiresAt && !owner.cancelled && !owner.manualHold &&
                    owner.gate.valid(token, nowMs);
        }

        @Override public void close() {
            if (multiPermit != null) multiPermit.close();
            else owner.stop();
        }
    }

    private void refreshGate(Engine engine, long now) {
        gate.publish(!cancelled && !manualHold && engine.shutdownRecommended(now), now);
    }

    // All engine calls happen on a single worker. Times are monotonic milliseconds.
    static final class Engine {
        // Retain legacy constants for previous default-mode tests.
        static final long FRESH_MS = Timing.DEFAULT.silenceMs();
        static final long GRACE_MS = Timing.DEFAULT.graceMs();
        private final Timing timing;
        static final long MAX_GAP_MS = 4000;
        private final Map<String, Long> trusted = new HashMap<>();
        private long previous = -1;
        private boolean held;
        private boolean interrupted;

        Engine(String... ids) { this(Timing.DEFAULT, ids); }

        Engine(Timing timing, String... ids) {
            if (timing == null) throw new IllegalArgumentException("Missing decision timing");
            this.timing = timing;
            for (String id : ids) trusted.put(id, -1L);
        }

        // Return true when any pending or active transport session must be discarded.
        boolean tick(long now, boolean hold) {
            boolean gap = previous >= 0 && (now < previous || now - previous > MAX_GAP_MS);
            boolean reset = gap;
            if (reset) {
                for (Map.Entry<String, Long> entry : trusted.entrySet()) entry.setValue(-1L);
                interrupted = gap;
            }
            previous = now;
            held = held || hold;
            return reset;
        }

        // Called only after the existing verifier accepts a fresh heartbeat.
        void verified(String id, long now) {
            if (held || !trusted.containsKey(id)) return;
            trusted.put(id, now);
            interrupted = false;
        }

        boolean shutdownRecommended(long now) {
            if (held || interrupted || previous < 0 || now < previous ||
                    now - previous > MAX_GAP_MS) return false;
            long latest = -1;
            for (long seen : trusted.values()) latest = Math.max(seen, latest);
            return latest >= 0 && now >= latest &&
                    now - latest >= timing.totalMs();
        }

        String decision(long now) {
            if (held) return "Manual hold - keep hotspot on";
            if (interrupted || previous < 0 || now < previous || now - previous > MAX_GAP_MS)
                return "Unknown - waiting for fresh evidence";
            long latest = -1;
            for (long seen : trusted.values()) latest = Math.max(seen, latest);
            if (latest < 0) return "Waiting for a trusted heartbeat";
            long age = now - latest;
            if (age < 0) return "Unknown - waiting for fresh evidence";
            if (age < timing.silenceMs()) return "Keep hotspot on";
            long remaining = timing.totalMs() - age;
            if (remaining > 0) return "Grace period - " + ((remaining + 999) / 1000) + " s left";
            return "Would turn hotspot off (preview only)";
        }
    }

    /**
     * Read-only adapter for Step 12.3. Owns its receiver privately;
     * does not expose a shutdown lease, authorization or UI action.
     */
    public interface Observation {
        String run(AuthHeartbeatReceiver.Clock clock);
        void stop();
        String status(long now);
    }

    public static final class Preview implements Observation {
        private final DecisionMonitor owner;
        private volatile Sample latest;

        public Preview() { this(Timing.DEFAULT); }
        public Preview(Timing timing) { owner = new DecisionMonitor(timing); }

        private static final class Sample {
            final String text;
            final long sampledAt;
            Sample(String text, long sampledAt) {
                this.text = text;
                this.sampledAt = sampledAt;
            }
        }

        public String run(AuthHeartbeatReceiver.Clock clock) {
            try {
                return owner.runInternal(clock, null, this);
            } finally {
                latest = null;
            }
        }

        // Package-private loopback test entry, never used by the Android service.
        String listen(SecretKey key, AuthHeartbeatReceiver.Clock clock,
                      InetAddress local) throws Exception {
            try {
                return owner.listenInternal(key, clock, null, local, this);
            } finally {
                latest = null;
            }
        }

        private void publish(String text, long sampledAt) {
            latest = new Sample(text, sampledAt);
        }

        public void stop() {
            owner.stop();
            latest = null;
        }

        private boolean hasFreshRecommendationSample(long now) {
            Sample sample = latest;
            return sample != null && sample.sampledAt >= 0 && now >= sample.sampledAt &&
                    now - sample.sampledAt <= RecommendationGate.MAX_SAMPLE_AGE_MS &&
                    sample.text.startsWith("Would turn hotspot off (preview only)");
        }

        public String status(long now) {
            Sample sample = latest;
            if (owner.cancelled) return "Stopped. Presence unknown.";
            if (sample == null) return "Waiting for receiver evidence. No shutdown recommendation.";
            return renderPreview(sample.text, sample.sampledAt, now,
                    owner.canOfferShutdown(now));
        }
    }

    /**
     * Step 12.4 manual review. A ticket is scoped to a particular receiver
     * and continuous absence epoch. It is not consent or an action token.
     * The UI must separately obtain explicit confirmation before claim.
     */
    public static final class ReviewTicket {
        private final Review source;
        private final long epoch;
        private ReviewTicket(Review source, long epoch) {
            this.source = source;
            this.epoch = epoch;
        }
    }

    public static final class Review implements Observation {
        private final Preview preview;

        public Review() { this(Timing.DEFAULT); }
        public Review(Timing timing) { preview = new Preview(timing); }

        // offer/claim are called only on the service main thread.
        private ReviewTicket cached;

        @Override public String run(AuthHeartbeatReceiver.Clock clock) {
            return preview.run(clock);
        }

        String listen(SecretKey key, AuthHeartbeatReceiver.Clock clock,
                      InetAddress local) throws Exception {
            return preview.listen(key, clock, local);
        }

        @Override public void stop() { preview.stop(); }

        @Override public String status(long now) { return preview.status(now); }

        public ReviewTicket offer(long now, long sessionDeadline) {
            DecisionMonitor receiver = preview.owner;
            if (now < 0 || now >= sessionDeadline || receiver.cancelled ||
                    receiver.manualHold || !preview.hasFreshRecommendationSample(now)) return null;
            long epoch = receiver.gate.offerToken(now);
            if (epoch < 0) return null;
            if (cached == null || cached.epoch != epoch) cached = new ReviewTicket(this, epoch);
            return cached;
        }

        public ShutdownLease claim(ReviewTicket ticket, long now, long sessionDeadline) {
            if (ticket == null || ticket.source != this || offer(now, sessionDeadline) != ticket)
                return null;
            DecisionMonitor receiver = preview.owner;
            long token = receiver.gate.claimExact(ticket.epoch, now);
            if (token < 0) return null;
            // Cap the lease at both the lab deadline and the explicit 30 s authorization.
            long expiresAt = Math.min(sessionDeadline, now > Long.MAX_VALUE - 30000
                    ? Long.MAX_VALUE : now + 30000);
            return new ShutdownLease(receiver, token, expiresAt);
        }
    }

    // Pure formatting / freshness gate. A text message alone is not evidence.
    static String renderPreview(String text, long sampledAt, long now, boolean eligible) {
        if (sampledAt < 0 || now < sampledAt ||
                now - sampledAt > RecommendationGate.MAX_SAMPLE_AGE_MS) {
            return "Unknown - receiver evidence is stale. No shutdown recommendation.";
        }
        String preview = "Would turn hotspot off (preview only)";
        if (text.startsWith(preview)) {
            if (!eligible) return "Unknown - recommendation withdrawn. No shutdown.";
            return "DRY RUN - shutdown recommended (no action)" + text.substring(preview.length());
        }
        return text;
    }

    public String run(AuthHeartbeatReceiver.Clock clock, AuthHeartbeatReceiver.Progress progress) {
        return runInternal(clock, progress, null);
    }

    private String runInternal(AuthHeartbeatReceiver.Clock clock,
                               AuthHeartbeatReceiver.Progress progress, Preview preview) {
        try {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            Key key = store.getKey("tg.hmac.v1.laptop01", null);
            if (!(key instanceof SecretKey)) return "Unknown - saved key unavailable. No action.";
            return listenInternal((SecretKey) key, clock, progress, null, preview);
        } catch (BindException e) {
            return "Unknown - UDP 45678 is busy. Stop other tests.";
        } catch (Exception e) {
            return cancelled ? "Stopped. No action." : "Unknown - " + e.getClass().getSimpleName() + ". No action.";
        }
    }

    String listen(SecretKey key, AuthHeartbeatReceiver.Clock clock,
                  AuthHeartbeatReceiver.Progress progress, InetAddress local) throws Exception {
        return listenInternal(key, clock, progress, local, null);
    }

    private String listenInternal(SecretKey key, AuthHeartbeatReceiver.Clock clock,
                                  AuthHeartbeatReceiver.Progress progress, InetAddress local,
                                  Preview preview) throws Exception {
        Engine engine = new Engine(timing, LAPTOP);
        PresenceMonitor.Tracker tracker = new PresenceMonitor.Tracker(key);
        try (DatagramSocket udp = new DatagramSocket(null)) {
            socket = udp;
            if (cancelled) return "Stopped. No action.";
            udp.setReuseAddress(false);
            udp.bind(new InetSocketAddress(local, 45678));
            udp.setSoTimeout(250);
            byte[] buf = new byte[256];
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            long refresh = 0;
            String last = null;
            while (!cancelled) {
                long now = clock.nowMs();
                if (engine.tick(now, manualHold)) {
                    tracker = new PresenceMonitor.Tracker(key);
                    refresh = 0;
                }
                tracker.expire(now);
                refreshGate(engine, now);
                if (now >= refresh) {
                    String message = engine.decision(now) + "\n\n" + tracker.status(now, timing.silenceMs());
                    if (preview != null) {
                        // Publish periodically even when waiting and text is unchanged.
                        // Stamp the evidence with the actual engine sample time.
                        preview.publish(message, now);
                    } else if (!message.equals(last)) {
                        progress.show(message);
                        last = message;
                    }
                    refresh = now + 250;
                }
                packet.setLength(buf.length);
                try { udp.receive(packet); }
                catch (SocketTimeoutException timeout) { continue; }
                if (cancelled) break;
                now = clock.nowMs();
                if (engine.tick(now, manualHold)) {
                    tracker = new PresenceMonitor.Tracker(key);
                    refresh = 0;
                }
                refreshGate(engine, now);
                String wire = new String(buf, 0, packet.getLength(), StandardCharsets.US_ASCII);
                long before = tracker.verified;
                String reply = tracker.process(packet.getSocketAddress(), wire, now);
                if (tracker.verified > before) {
                    engine.verified(LAPTOP, now);
                    refreshGate(engine, now);
                    refresh = 0;
                }
                if (reply != null && !cancelled) {
                    byte[] out = reply.getBytes(StandardCharsets.US_ASCII);
                    udp.send(new DatagramPacket(out, out.length, packet.getSocketAddress()));
                }
            }
            return "Stopped. No action.";
        } catch (SocketException e) {
            if (cancelled) return "Stopped. No action.";
            throw e;
        } finally {
            gate.invalidate();
            socket = null;
        }
    }
}