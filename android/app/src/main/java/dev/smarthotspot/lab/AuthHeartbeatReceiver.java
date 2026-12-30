package dev.smarthotspot.lab;

import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.SecretKey;

/** One foreground test, one device, one session. Run on a worker thread. */
public final class AuthHeartbeatReceiver {
    public interface Clock { long nowMs(); }
    public interface Progress { void show(String message); }
    private static final int PORT = 45678;
    private static final String ALIAS = "tg.hmac.v1.laptop01";
    private volatile boolean cancelled;
    private volatile DatagramSocket current;

    public void stop() {
        cancelled = true;
        DatagramSocket s = current;
        if (s != null) s.close();
    }

    public String runTest(Clock clock, Progress events) {
        try {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            Key handle = store.getKey(ALIAS, null);
            if (!(handle instanceof SecretKey)) return "No laptop01 key in this app. Check the installed build.";
            return listen((SecretKey)handle, clock, events, null);
        } catch (BindException e) {
            return "Port 45678 is busy. Stop the old 8.5 test and retry.";
        } catch (Exception e) {
            return cancelled ? "Stopped." : "Check failed (" + e.getClass().getSimpleName() + ").";
        }
    }

    // A loopback bind address is used only by the separate desktop test harness.
    String listen(SecretKey key, Clock clock, Progress events, InetAddress bindAddress)
            throws IOException, GeneralSecurityException {
        Session session = new Session(key);
        if (cancelled) return "Stopped.";
        try (DatagramSocket socket = new DatagramSocket(null)) {
            current = socket;
            if (cancelled) return "Stopped.";
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress(bindAddress, PORT));
            socket.setSoTimeout(300);
            long started = clock.nowMs();
            events.show("Listening on UDP 45678. Start the laptop sender within 60 seconds.");
            // Larger than either valid input. A truncated oversized datagram still fails validation.
            byte[] buf = new byte[256];
            DatagramPacket in = new DatagramPacket(buf, buf.length);
            long lastReport = -1000;
            while (!cancelled) {
                if (session.expired(clock.nowMs(), started)) break;
                in.setLength(buf.length);
                try { socket.receive(in); }
                catch (SocketTimeoutException timeout) { continue; }
                long now = clock.nowMs();
                if (session.expired(now, started) || cancelled) break;
                int before = session.count;
                String packet = new String(in.getData(), in.getOffset(), in.getLength(), StandardCharsets.US_ASCII);
                String reply = session.process(in.getSocketAddress(), packet, now);
                if (reply != null) {
                    byte[] out = reply.getBytes(StandardCharsets.US_ASCII);
                    socket.send(new DatagramPacket(out, out.length, in.getSocketAddress()));
                    events.show("Challenge sent. Waiting for an authenticated heartbeat.");
                } else if (before != session.count) {
                    if (session.count == 5) return "PASS - laptop01 verified 5/5. Ignored " + session.ignored + ".";
                    events.show(session.summary());
                    if (session.highest == 5) break;
                } else if (now - lastReport >= 1000) {
                    lastReport = now;
                    events.show(session.summary());
                }
            }
            return cancelled ? "Stopped." : "Incomplete. " + session.summary() + " Start a new test on both devices.";
        } finally { current = null; }
    }

    static final class Session {
        private static final Pattern HELLO = Pattern.compile("TGHELLO1[|]laptop01[|]([0-9a-f]{32})[|]([0-9a-f]{64})");
        private static final Pattern BEAT = Pattern.compile("TG1[|]laptop01[|]([0-9a-f]{32})[|]([1-5])[|]([0-9a-f]{64})");
        private final Mac mac;
        private final SecureRandom rng = new SecureRandom();
        private SocketAddress peer;
        private String id;
        private long issued;
        int highest, count, ignored;

        Session(SecretKey key) throws GeneralSecurityException {
            mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
        }
        boolean expired(long now, long started) {
            return peer == null ? now - started >= 60000 : now - issued >= 20000;
        }
        String summary() {
            return "laptop01 verified " + count + "/5. Ignored " + ignored + ".";
        }
        private static String hex(byte[] data) {
            String digits = "0123456789abcdef";
            StringBuilder out = new StringBuilder(data.length*2);
            for (byte b : data) out.append(digits.charAt((b & 255) >>> 4)).append(digits.charAt(b & 15));
            return out.toString();
        }
        private String sign(String body) {
            return hex(mac.doFinal(body.getBytes(StandardCharsets.US_ASCII)));
        }
        private boolean valid(String wire, String tag) {
            String expected = sign(wire.substring(0, wire.lastIndexOf('|')));
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                    tag.getBytes(StandardCharsets.US_ASCII));
        }
        // Only the first authenticated hello can open the test session. It grants no presence.
        String process(SocketAddress from, String wire, long now) {
            if (peer == null) {
                Matcher h = HELLO.matcher(wire);
                if (h.matches() && valid(wire, h.group(2))) {
                    byte[] fresh = new byte[16];
                    rng.nextBytes(fresh);
                    id = hex(fresh);
                    String body = "TGCHALLENGE1|laptop01|" + h.group(1) + "|" + id;
                    String reply = body + "|" + sign(body);
                    peer = from;
                    issued = now;
                    return reply;
                }
            } else if (peer.equals(from) && now - issued < 20000) {
                Matcher b = BEAT.matcher(wire);
                if (b.matches() && id.equals(b.group(1))) {
                    int seq = b.group(2).charAt(0) - '0';
                    // An unauthenticated sequence number can never advance the counter.
                    if (seq > highest && valid(wire, b.group(3))) {
                        highest = seq;
                        count++;
                        return null;
                    }
                }
            }
            ignored++;
            return null;
        }
    }
}
