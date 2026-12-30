package dev.smarthotspot.lab;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import javax.crypto.SecretKey;

/** Single-laptop foreground lab. No permission to change tethering, no shutdown action. */
public final class PresenceMonitor {
    private static final int PORT = 45678;
    private volatile boolean cancelled;
    private volatile DatagramSocket socket;

    public void stop() {
        cancelled = true;
        DatagramSocket live = socket;
        if (live != null) live.close();
    }

    public String run(AuthHeartbeatReceiver.Clock clock, AuthHeartbeatReceiver.Progress updates) {
        try {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            Key key = store.getKey("tg.hmac.v1.laptop01", null);
            if (!(key instanceof SecretKey)) return "Unavailable - no laptop01 key in this app.";
            return listen((SecretKey) key, clock, updates, null);
        } catch (BindException busy) {
            return "Unavailable - UDP 45678 is busy. Stop the other test.";
        } catch (Exception failure) {
            return cancelled ? "Stopped." : "Unavailable - " + failure.getClass().getSimpleName() + ". Restart the monitor.";
        }
    }

    // Clock values come from Android elapsedRealtime. Tests can supply a simulated clock.
    static final class Tracker {
        static final long QUIET_MS = 10000;
        private final SecretKey key;
        private AuthHeartbeatReceiver.Session current, pending;
        private long pendingAt, helloAt = -1000;
        long lastSeen = -1, verified, ignored, sessions;

        Tracker(SecretKey key) { this.key = key; }

        void expire(long now) {
            if (pending != null && now - pendingAt >= 4000) pending = null;
            if (current != null && (now - lastSeen >= QUIET_MS || current.expired(now, 0))) current = null;
        }

        private boolean accept(AuthHeartbeatReceiver.Session session, SocketAddress from,
                               String wire, long now) {
            if (session == null) return false;
            int before = session.count;
            session.process(from, wire, now);
            return session.count > before;
        }

        String process(SocketAddress from, String wire, long now) throws GeneralSecurityException {
            expire(now);
            if (wire.startsWith("TGHELLO1|")) {
                // Bound the work and pending state. A greeting never resets an active session.
                if (pending == null && now - helloAt >= 500) {
                    helloAt = now;
                    AuthHeartbeatReceiver.Session candidate = new AuthHeartbeatReceiver.Session(key);
                    String reply = candidate.process(from, wire, now);
                    if (reply != null) {
                        pending = candidate;
                        pendingAt = now;
                        return reply;
                    }
                }
                ignored++;
                return null;
            }
            if (accept(pending, from, wire, now)) {
                current = pending;
                pending = null;
                sessions++;
            } else if (!accept(current, from, wire, now)) {
                ignored++;
                return null;
            }
            // This is the only place a verified heartbeat refreshes presence.
            verified++;
            lastSeen = now;
            return null;
        }

        String state(long now) { return state(now, QUIET_MS); }

        // Display only: decision timing does not extend the transport session TTL.
        private String state(long now, long silenceMs) {
            if (lastSeen < 0) return "Waiting";
            if (now < lastSeen) return "Unknown";
            return now - lastSeen < silenceMs ? "Active" : "Quiet";
        }

        String status(long now) { return status(now, QUIET_MS); }

        String status(long now, long silenceMs) {
            String age = lastSeen < 0 ? "Listening on UDP 45678" :
                    "Last verified " + (now - lastSeen) / 1000 + " s ago";
            return state(now, silenceMs) + " - laptop01\n" + age + "\nVerified " + verified +
                    "   Sessions " + sessions + "   Ignored " + ignored;
        }
    }

    String listen(SecretKey key, AuthHeartbeatReceiver.Clock clock,
                  AuthHeartbeatReceiver.Progress updates, InetAddress local) throws Exception {
        Tracker data = new Tracker(key);
        try (DatagramSocket udp = new DatagramSocket(null)) {
            socket = udp;
            if (cancelled) return "Stopped.";
            udp.setReuseAddress(false);
            udp.bind(new InetSocketAddress(local, PORT));
            udp.setSoTimeout(250);
            byte[] buf = new byte[256];
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            long nextUpdate = 0;
            String displayed = null;
            while (!cancelled) {
                long now = clock.nowMs();
                data.expire(now);
                if (now >= nextUpdate) {
                    String status = data.status(now);
                    if (!status.equals(displayed)) {
                        updates.show(status);
                        displayed = status;
                    }
                    nextUpdate = now + 250;
                }
                packet.setLength(buf.length);
                try { udp.receive(packet); }
                catch (SocketTimeoutException timeout) { continue; }
                if (cancelled) break;
                String wire = new String(buf, 0, packet.getLength(), StandardCharsets.US_ASCII);
                String response = data.process(packet.getSocketAddress(), wire, clock.nowMs());
                if (response != null && !cancelled) {
                    byte[] bytes = response.getBytes(StandardCharsets.US_ASCII);
                    udp.send(new DatagramPacket(bytes, bytes.length, packet.getSocketAddress()));
                }
            }
            return "Stopped.";
        } catch (SocketException e) {
            if (cancelled) return "Stopped.";
            throw e;
        } finally { socket = null; }
    }
}
