package dev.smarthotspot.lab;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.SecretKey;

/** 14.5F presence, dry-run and revocable one-use review evidence. No UI action calls. */
public final class MultiDeviceMonitor {
    static final int PORT = 45679;
    static final long QUIET_MS = 10000L;
    static final long TEST_MS = 300000L;
    static final long GRACE_MS = 20000L;
    static final long DISCOVERY_MS = 10000L;
    static final long MAX_EVIDENCE_GAP_MS = 3000L;
    private static final long PENDING_MS = 4000L, SESSION_MS = 20000L;
    private static final String LEGACY = "laptop01", ACTIVE_ALIAS = "tg.hmac.v1.laptop01";
    private static final String STAGED_PREFIX = "tg.staged.hmac.v1.";
    private static final String ALG = "HmacSHA256";
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9]{2,7}");
    private static final Pattern RESERVED = Pattern.compile("con|prn|aux|nul|com[1-9]|lpt[1-9]");
    private static final Pattern NONCE = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern TAG = Pattern.compile("[0-9a-f]{64}");

    public interface Clock { long nowMs(); }
    public interface Progress {
        void show(String message);
        // Legacy callback remains compatible. The consumer receives one paired text/snapshot update.
        default void show(String message, LiveSessionSnapshot snapshot) { show(message); }
    }
    private final boolean decisionPreview, reviewEnabled, sessionAware;
    private final int durationMinutes;
    private final DecisionMonitor.Timing timing;
    private final ReviewGate reviewGate = new ReviewGate();
    public MultiDeviceMonitor() { this(false, false); }
    public MultiDeviceMonitor(boolean decisionPreview) { this(decisionPreview, false); }
    public MultiDeviceMonitor(boolean decisionPreview, boolean reviewEnabled) {
        this(decisionPreview, reviewEnabled, AutomaticConsent.DEFAULT_MINUTES, DecisionMonitor.Timing.DEFAULT);
    }

    /** Immutable per-run options; fixed legacy callers retain their original defaults. */
    public MultiDeviceMonitor(boolean decisionPreview, boolean reviewEnabled,
                              int durationMinutes, DecisionMonitor.Timing timing) {
        this(decisionPreview, reviewEnabled, durationMinutes, timing, false);
    }

    /** 17.3C: session enrollment supports preview and explicit review; service selects the mode. */
    public MultiDeviceMonitor(boolean decisionPreview, boolean reviewEnabled,
                              int durationMinutes, DecisionMonitor.Timing timing, boolean sessionAware) {
        if (sessionAware && !decisionPreview)
            throw new IllegalArgumentException("Session enrollment requires a decision engine");
        if (reviewEnabled && !decisionPreview) throw new IllegalArgumentException("Review requires a decision engine");
        if (!AutomaticConsent.supportedMinutes(durationMinutes) || timing == null)
            throw new IllegalArgumentException("Invalid multi-device session options");
        this.decisionPreview = decisionPreview;
        this.reviewEnabled = reviewEnabled;
        this.sessionAware = sessionAware;
        this.durationMinutes = durationMinutes;
        this.timing = timing;
    }

    private String expiredMessage() {
        return durationMinutes == AutomaticConsent.DEFAULT_MINUTES
                ? "Five-minute deadline reached. Stopped; presence unknown."
                : "Selected session deadline reached. Stopped; presence unknown.";
    }

    private volatile boolean cancelled;
    private volatile DatagramSocket socket;

    static boolean validId(String id) {
        return id != null && ID.matcher(id).matches() && !RESERVED.matcher(id).matches();
    }

    public void stop() {
        cancelled = true;
        reviewGate.invalidate();
        DatagramSocket current = socket;
        if (current != null) current.close();
    }

    /** Opaque identity of one continuous all-quiet recommendation. Not authorization. */
    public static final class ReviewTicket {
        private ReviewTicket() { }
    }

    /** Synchronized evidence; no formatted UI text or mutable tracker is read by the UI. */
    static final class ReviewGate {
        static final long MAX_SAMPLE_AGE_MS = 1500L, AUTH_MS = 30000L;
        private long deadline = -1, sampledAt = -1, epoch;
        private boolean recommended, processing, claimed, closed;
        private ReviewTicket ticket;

        synchronized void begin(long deadline) {
            if (this.deadline >= 0 || closed || deadline <= 0) throw new IllegalStateException("Review already begun");
            this.deadline = deadline;
        }
        synchronized void beginPacket() { if (!closed) processing = true; }
        synchronized void publish(boolean eligible, long now) {
            if (closed || deadline < 0) return;
            if (now < 0 || now >= deadline || (sampledAt >= 0 && now < sampledAt)) {
                invalidate();
                return;
            }
            if (recommended && (!eligible || now - sampledAt > MAX_SAMPLE_AGE_MS)) {
                epoch++;
                ticket = null;
            }
            recommended = eligible;
            sampledAt = now;
            processing = false;
            if (eligible && !claimed && ticket == null) ticket = new ReviewTicket();
        }
        synchronized void invalidate() {
            closed = true;
            recommended = false;
            processing = false;
            ticket = null;
            epoch++;
        }
        private boolean fresh(long now) {
            return !closed && !processing && recommended && sampledAt >= 0 &&
                    now >= sampledAt && now < deadline && now - sampledAt <= MAX_SAMPLE_AGE_MS;
        }
        synchronized ReviewTicket offer(long now) {
            return !claimed && fresh(now) ? ticket : null;
        }
        static final class Claim {
            final long epoch, expiresAt;
            private Claim(long epoch, long expiresAt) {
                this.epoch = epoch; this.expiresAt = expiresAt;
            }
        }
        synchronized Claim claim(ReviewTicket expected, long now) {
            if (expected == null || offer(now) != expected) return null;
            claimed = true;
            ticket = null;
            long limit = now > Long.MAX_VALUE - AUTH_MS ? Long.MAX_VALUE : now + AUTH_MS;
            return new Claim(epoch, Math.min(deadline, limit));
        }
        synchronized boolean valid(Claim claim, long now) {
            return claim != null && claimed && claim.epoch == epoch &&
                    now < claim.expiresAt && fresh(now);
        }
    }

    public ReviewTicket offer(long now) {
        return reviewEnabled && !cancelled ? reviewGate.offer(now) : null;
    }

    /** Only the explicit review-confirmation UI calls this. */
    public DecisionMonitor.ShutdownLease claim(ReviewTicket ticket, long now) {
        if (!reviewEnabled || cancelled) return null;
        ReviewGate.Claim claim = reviewGate.claim(ticket, now);
        return claim == null ? null :
                DecisionMonitor.ShutdownLease.fromMultiDevice(new ShutdownPermit(this, claim));
    }

    // Created only by this receiver after its exact one-use claim.
    static final class ShutdownPermit implements AutoCloseable {
        private final MultiDeviceMonitor owner;
        private final ReviewGate.Claim claim;
        private ShutdownPermit(MultiDeviceMonitor owner, ReviewGate.Claim claim) {
            this.owner = owner; this.claim = claim;
        }
        boolean isValid(long now) {
            return !owner.cancelled && owner.reviewGate.valid(claim, now);
        }
        @Override public void close() { owner.stop(); }
    }

    private static SecretKey readKey(KeyStore store, String alias) throws Exception {
        Key key = store.getKey(alias, null);
        if (!(key instanceof SecretKey) || !ALG.equalsIgnoreCase(key.getAlgorithm())) {
            throw new GeneralSecurityException("Stored key unavailable");
        }
        return (SecretKey) key;
    }

    // Fixed snapshot of the legacy key plus staged additional keys, read-only.
    private static Map<String, SecretKey> loadKeys() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        Map<String, SecretKey> keys = new TreeMap<>();
        keys.put(LEGACY, readKey(store, ACTIVE_ALIAS));
        for (String alias : Collections.list(store.aliases())) {
            if (!alias.startsWith(STAGED_PREFIX)) continue;
            String id = alias.substring(STAGED_PREFIX.length());
            if (!validId(id) || LEGACY.equals(id) || keys.size() >= 9)
                throw new GeneralSecurityException("Invalid staged inventory");
            keys.put(id, readKey(store, alias));
        }
        return keys;
    }

    public String run(Clock clock, Progress progress) {
        return runUntil(clock, progress, Long.MAX_VALUE);
    }

    /** Background service shares its original elapsed-realtime deadline with this worker. */
    public String runUntil(Clock clock, Progress progress, long stopAt) {
        try {
            if (cancelled) return "Stopped. Presence unknown.";
            if (clock.nowMs() >= stopAt) return expiredMessage();
            return listen(loadKeys(), clock, progress, null, stopAt);
        } catch (BindException e) {
            return "Unavailable - UDP 45679 is busy. Stop the other multi-device test.";
        } catch (Exception e) {
            return cancelled ? "Stopped. Presence unknown." :
                    "Unavailable - " + e.getClass().getSimpleName() + ". Check saved pairing and restart.";
        }
    }

    static String hex(byte[] data) {
        char[] out = new char[data.length * 2];
        String digits = "0123456789abcdef";
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 255;
            out[i * 2] = digits.charAt(v >>> 4);
            out[i * 2 + 1] = digits.charAt(v & 15);
        }
        return new String(out);
    }
    private static final class Session {
        final SocketAddress peer;
        final String nonce;
        final long issued;
        int highest;
        Session(SocketAddress peer, String nonce, long issued) {
            this.peer = peer; this.nonce = nonce; this.issued = issued;
        }
        boolean fresh(long now, long ttl) { return now >= issued && now - issued < ttl; }
        boolean matches(SocketAddress from, String challenge, int seq, long now) {
            return fresh(now, SESSION_MS) && peer.equals(from) &&
                    nonce.equals(challenge) && seq > highest;
        }
    }

    static final class Tracker {
        final String id;
        private final long decisionSilenceMs;
        private final Mac mac;
        private final SecureRandom rng;
        private Session current, pending;
        private long lastHello = -1;
        long lastSeen = -1, firstVerifiedAt = -1, verified, sessions, ignored;
        Tracker(String id, SecretKey key, SecureRandom rng, long decisionSilenceMs) throws GeneralSecurityException {
            this.id = id; this.rng = rng;
            this.decisionSilenceMs = decisionSilenceMs;
            mac = Mac.getInstance(ALG);
            mac.init(key);
        }
        private String sign(String body) {
            return hex(mac.doFinal(body.getBytes(StandardCharsets.US_ASCII)));
        }
        private boolean valid(String wire, String signature) {
            String expected = sign(wire.substring(0, wire.lastIndexOf('|')));
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                    signature.getBytes(StandardCharsets.US_ASCII));
        }
        void expire(long now) {
            if (pending != null && !pending.fresh(now, PENDING_MS)) pending = null;
            // Keep authentication transport TTL/inactivity identical to earlier versions.
            // User-selected silence affects decision/display only, not replay protections.
            if (current != null && (!current.fresh(now, SESSION_MS) ||
                    now < lastSeen || now - lastSeen >= QUIET_MS)) current = null;
        }
        String state(long now) {
            if (lastSeen < 0) return "Waiting";
            if (now < lastSeen) return "Unknown";
            return now - lastSeen < decisionSilenceMs ? "Active" : "Quiet";
        }
        String status(long now) {
            return state(now) + " - " + id + "\n" +
                    (lastSeen < 0 ? "No verified heartbeat yet" :
                            "Last verified " + Math.max(0L, now - lastSeen) / 1000L + " s ago") +
                    "\nVerified " + verified + "   Sessions " + sessions + "   Ignored " + ignored;
        }
        String process(SocketAddress from, String wire, String[] f, long now) {
            expire(now);
            if ("TGHELLO1".equals(f[0])) {
                if (f.length == 4 && NONCE.matcher(f[2]).matches() &&
                        TAG.matcher(f[3]).matches() && pending == null &&
                        (lastHello < 0 || (now >= lastHello && now - lastHello >= 500L)) &&
                        valid(wire, f[3])) {
                    byte[] challenge = new byte[16]; rng.nextBytes(challenge);
                    String nonce = hex(challenge);
                    pending = new Session(from, nonce, now);
                    lastHello = now;
                    String body = "TGCHALLENGE1|" + id + "|" + f[2] + "|" + nonce;
                    return body + "|" + sign(body);
                }
            } else if ("TG1".equals(f[0]) && f.length == 5 &&
                    NONCE.matcher(f[2]).matches() && f[3].length() == 1 &&
                    f[3].charAt(0) >= '1' && f[3].charAt(0) <= '5' &&
                    TAG.matcher(f[4]).matches()) {
                int seq = f[3].charAt(0) - '0';
                Session match = null;
                if (pending != null && pending.matches(from, f[2], seq, now)) match = pending;
                else if (current != null && current.matches(from, f[2], seq, now)) match = current;
                if (match != null && valid(wire, f[4])) {
                    if (match == pending) {
                        current = pending; pending = null; sessions++;
                    }
                    match.highest = seq;
                    if (verified == 0) firstVerifiedAt = now;
                    verified++;
                    lastSeen = now;
                    return null;
                }
            }
            ignored++;
            return null;
        }
    }

    static final class Engine {
        final Map<String, Tracker> trackers = new TreeMap<>();
        final DecisionMonitor.Timing timing;
        long unknown;
        Engine(Map<String, SecretKey> keys) throws GeneralSecurityException {
            this(keys, DecisionMonitor.Timing.DEFAULT);
        }
        Engine(Map<String, SecretKey> keys, DecisionMonitor.Timing timing) throws GeneralSecurityException {
            this.timing = Objects.requireNonNull(timing, "Missing decision timing");
            if (!keys.containsKey(LEGACY) || keys.size() > 9)
                throw new GeneralSecurityException("Invalid inventory");
            SecureRandom rng = new SecureRandom();
            for (Map.Entry<String, SecretKey> entry : keys.entrySet()) {
                if (!validId(entry.getKey())) throw new GeneralSecurityException("Invalid ID");
                trackers.put(entry.getKey(), new Tracker(entry.getKey(), entry.getValue(), rng, timing.silenceMs()));
            }
        }
        String process(SocketAddress peer, String wire, long now) {
            // Oversized, malformed, unknown identities never allocate a tracker or grant presence.
            if (wire.length() > 160 || wire.length() < 1) { unknown++; return null; }
            String[] f = wire.split("\\|", -1);
            if (f.length < 2 || (!"TG1".equals(f[0]) && !"TGHELLO1".equals(f[0]))) {
                unknown++; return null;
            }
            Tracker tracker = trackers.get(f[1]);
            if (tracker == null) { unknown++; return null; }
            return tracker.process(peer, wire, f, now);
        }
        String status(long now, long remainingMs) {
            return status(now, remainingMs, false);
        }

        String status(long now, long remainingMs, boolean sessionAware) {
            StringBuilder out = new StringBuilder("Listening on UDP 45679 • ")
                    .append((Math.max(0L, remainingMs) + 999L) / 1000L).append(" s left")
                    .append("\nUnknown or malformed packets: ").append(unknown);
            if (sessionAware) {
                int enrolled = 0;
                for (Tracker tracker : trackers.values()) if (tracker.verified > 0) enrolled++;
                out.append("\nSession participants: ").append(enrolled).append(" / ").append(trackers.size())
                        .append(" saved trusted devices");
            }
            for (Tracker tracker : trackers.values()) {
                tracker.expire(now);
                String status = tracker.status(now);
                if (sessionAware && tracker.verified == 0)
                    status = "Not yet enrolled - " + tracker.id + "\nNo verified heartbeat yet\nVerified 0   Sessions " +
                            tracker.sessions + "   Ignored " + tracker.ignored;
                out.append("\n\n").append(status);
            }
            return out.toString();
        }
    }

    /**
     * One run, one fixed inventory. Only authenticated tracker state is consulted.
     * The grace period starts when all-quiet is actually observed on a live tick,
     * never retroactively after an unobserved interval. No UI action is issued.
     */
    static final class DecisionPreview {
        private final Engine engine;
        private final long deadline;
        private final boolean sessionAware;
        private long lastEvaluation;
        private long quietSince = -1L;
        private String terminal;
        private boolean eligible;
        private LiveSessionSnapshot.Stage displayStage = LiveSessionSnapshot.Stage.WAITING;
        private long displayDeadline = -1L;
        boolean recommended() { return eligible; }

        DecisionPreview(Engine engine, long started, long deadline) {
            this(engine, started, deadline, false);
        }

        DecisionPreview(Engine engine, long started, long deadline, boolean sessionAware) {
            if (started < 0 || deadline <= started || engine.trackers.isEmpty())
                throw new IllegalArgumentException("Invalid run");
            this.engine = engine;
            this.sessionAware = sessionAware;
            this.lastEvaluation = started;
            this.deadline = deadline;
        }

        // Pure presentation metadata: the existing decision branch selects its label and deadline.
        private String display(LiveSessionSnapshot.Stage stage, long endsAt, String message) {
            displayStage = stage;
            displayDeadline = endsAt;
            return message;
        }

        LiveSessionSnapshot snapshot(long now) {
            return LiveSessionSnapshot.capture(engine, displayStage, now, deadline, displayDeadline);
        }

        private String invalidate(String reason) {
            quietSince = -1L;
            terminal = reason;
            return display(LiveSessionSnapshot.Stage.UNAVAILABLE, -1L, terminal);
        }

        String evaluate(long now) {
            eligible = false;
            if (terminal != null) return terminal;
            if (now >= deadline)
                return invalidate("Session expired. No shutdown recommendation.");
            if (now < lastEvaluation || now - lastEvaluation > MAX_EVIDENCE_GAP_MS)
                return invalidate("Unknown - receiver evidence stale. No shutdown recommendation.");
            lastEvaluation = now;

            boolean waiting = false;
            boolean anyActive = false;
            int enrolled = 0;
            long firstVerified = Long.MAX_VALUE;
            for (Tracker tracker : engine.trackers.values()) {
                if (tracker.lastSeen > now)
                    return invalidate("Unknown - inconsistent receiver evidence. No shutdown recommendation.");
                if (sessionAware && ((tracker.verified > 0) != (tracker.lastSeen >= 0)))
                    return invalidate("Unknown - inconsistent enrollment evidence. No shutdown recommendation.");
                if (tracker.verified <= 0 || tracker.lastSeen < 0) {
                    waiting = true;
                } else {
                    if (sessionAware && (tracker.firstVerifiedAt < 0 || tracker.firstVerifiedAt > tracker.lastSeen))
                        return invalidate("Unknown - inconsistent enrollment evidence. No shutdown recommendation.");
                    enrolled++;
                    firstVerified = Math.min(firstVerified, tracker.firstVerifiedAt);
                    if (now - tracker.lastSeen < engine.timing.silenceMs()) anyActive = true;
                }
            }
            // The authenticated inventory stays fixed, but every verified identity is
            // enrolled for this run, including those first seen after discovery.
            if (sessionAware) {
                if (enrolled == 0) {
                    quietSince = -1L;
                    return display(LiveSessionSnapshot.Stage.WAITING, -1L,
                            "Keep hotspot on - waiting for the first verified trusted heartbeat.");
                }
                long discoveryElapsed = now - firstVerified;
                if (discoveryElapsed < DISCOVERY_MS) {
                    quietSince = -1L;
                    return display(LiveSessionSnapshot.Stage.DISCOVERING,
                            firstVerified + DISCOVERY_MS,
                            "Discovering trusted devices - " + ((DISCOVERY_MS - discoveryElapsed + 999L) / 1000L)
                            + " s left. No shutdown recommendation.");
                }
            }
            if (!sessionAware && waiting) {
                quietSince = -1L;
                return display(LiveSessionSnapshot.Stage.WAITING, -1L,
                        "Keep hotspot on - waiting for every monitored device to verify.");
            }
            if (anyActive) {
                quietSince = -1L;
                return display(LiveSessionSnapshot.Stage.ACTIVE, -1L,
                        sessionAware ? "Keep hotspot on - at least one enrolled trusted device is Active."
                        : "Keep hotspot on - at least one monitored device is Active.");
            }

            if (quietSince < 0) quietSince = now;
            long elapsed = now - quietSince;
            if (elapsed < engine.timing.graceMs()) {
                long remaining = (engine.timing.graceMs() - elapsed + 999L) / 1000L;
                return display(LiveSessionSnapshot.Stage.GRACE, quietSince + engine.timing.graceMs(),
                        (sessionAware ? "All enrolled devices Quiet. Grace period - " : "All monitored devices Quiet. Grace period - ")
                        + remaining + " s left.");
            }
            eligible = true;
            return display(LiveSessionSnapshot.Stage.ELIGIBLE, -1L,
                    "DRY RUN - shutdown recommended (no action)");
        }
    }

    // Desktop checks supply loopback bind and synthetic keys; app uses Android Keystore.
    String listen(Map<String, SecretKey> keys, Clock clock, Progress progress,
                  InetAddress local) throws Exception {
        return listen(keys, clock, progress, local, Long.MAX_VALUE);
    }

    String listen(Map<String, SecretKey> keys, Clock clock, Progress progress,
                  InetAddress local, long stopAt) throws Exception {
        Engine engine = new Engine(keys, timing);
        if (cancelled) return "Stopped. Presence unknown.";
        if (clock.nowMs() >= stopAt) return expiredMessage();
        try (DatagramSocket udp = new DatagramSocket(null)) {
            socket = udp;
            if (cancelled) return "Stopped. Presence unknown.";
            udp.setReuseAddress(false);
            udp.bind(new InetSocketAddress(local, PORT));
            udp.setSoTimeout(250);
            long start = clock.nowMs(), previous = start, nextUpdate = start;
            long durationMs = durationMinutes * 60_000L;
            long deadline = Math.min(stopAt, start > Long.MAX_VALUE - durationMs ? Long.MAX_VALUE : start + durationMs);
            if (start < 0L || start >= deadline)
                return expiredMessage();
            DecisionPreview preview = decisionPreview
                    ? new DecisionPreview(engine, start, deadline, sessionAware) : null;
            if (reviewEnabled) reviewGate.begin(deadline);
            byte[] buf = new byte[256];
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            while (!cancelled) {
                long now = clock.nowMs();
                if (now < previous || now - previous > MAX_EVIDENCE_GAP_MS)
                    return "Receiver evidence stale. Stopped; presence unknown.";
                if (now >= deadline)
                    return expiredMessage();
                previous = now;
                // Evaluate every receiver tick (also after individual received packets).
                String decision = preview == null ? null : preview.evaluate(now);
                if (reviewEnabled) {
                    reviewGate.publish(preview.recommended(), now);
                    if (preview.recommended())
                        decision = "Shutdown recommended - explicit confirmation required";
                }
                if (now >= nextUpdate) {
                    String presence = engine.status(now, deadline - now, sessionAware);
                    String message = decision == null ? presence : decision + "\n\n" + presence;
                    if (sessionAware && preview != null) progress.show(message, preview.snapshot(now));
                    else progress.show(message);
                    nextUpdate = now + 250L;
                }
                packet.setLength(buf.length);
                try { udp.receive(packet); }
                catch (SocketTimeoutException timeout) { continue; }
                if (cancelled) break;
                if (reviewEnabled) reviewGate.beginPacket();
                now = clock.nowMs();
                if (now < previous || now - previous > MAX_EVIDENCE_GAP_MS)
                    return "Receiver evidence stale. Stopped; presence unknown.";
                if (now >= deadline) return expiredMessage();
                // ASCII is the wire format; replacements cannot match the strict field checks.
                String wire = new String(buf, 0, packet.getLength(), StandardCharsets.US_ASCII);
                String reply = engine.process(packet.getSocketAddress(), wire, now);
                long after = clock.nowMs();
                if (after < now || after - previous > MAX_EVIDENCE_GAP_MS)
                    return "Receiver evidence stale. Stopped; presence unknown.";
                if (after >= deadline) return expiredMessage();
                if (reviewEnabled || sessionAware) {
                    boolean wasRecommended = preview.recommended();
                    preview.evaluate(after);
                    // All trusted recoveries and late enrollment are evaluated before
                    // publishing the next state; a late verified join also revokes the live review lease.
                    if (reviewEnabled) reviewGate.publish(preview.recommended(), after);
                    if (wasRecommended != preview.recommended()) nextUpdate = 0L;
                }
                if (reply != null && !cancelled) {
                    byte[] data = reply.getBytes(StandardCharsets.US_ASCII);
                    udp.send(new DatagramPacket(data, data.length, packet.getSocketAddress()));
                }
            }
            return "Stopped. Presence unknown.";
        } catch (SocketException e) {
            if (cancelled) return "Stopped. Presence unknown.";
            throw e;
        } finally { reviewGate.invalidate(); socket = null; }
    }
}