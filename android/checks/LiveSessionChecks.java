package dev.smarthotspot.lab;

import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import javax.crypto.SecretKey;

import static dev.smarthotspot.lab.LiveSessionSnapshot.Stage.*;
import static dev.smarthotspot.lab.LiveSessionSnapshot.Presence.NOT_ENROLLED;
import static dev.smarthotspot.lab.LiveSessionSnapshot.Presence.QUIET;
import static dev.smarthotspot.lab.LiveSessionSnapshot.Presence.UNKNOWN;

public final class LiveSessionChecks {
    private static int count;
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        System.out.println("PASS " + (++count) + " " + label);
    }
    private static LiveSessionSnapshot snap(SessionEnrollmentChecks.Fixture f) {
        return f.decision.snapshot(f.now);
    }
    public static void main(String[] args) throws Exception {
        SessionEnrollmentChecks.Fixture f = new SessionEnrollmentChecks.Fixture();
        LiveSessionSnapshot empty = snap(f);
        check(empty.stage == WAITING && empty.enrolledCount == 0 && empty.activeCount == 0 &&
                empty.devices.size() == 3, "Fixed inventory starts with no participants");
        check(empty.devices.stream().allMatch(d -> d.presence == NOT_ENROLLED &&
                empty.secondsSinceVerified(d) == -1), "No presence without authenticated heartbeat");
        check(empty.remainingSeconds(0) == 300 && empty.fractionRemaining(0,300000) == 1f,
                "Original deadline and full progress");
        check(empty.remainingSeconds(299999) == 1 && empty.remainingSeconds(300000) == 0,
                "Ceiling for display; expiry never becomes negative");
        check(empty.freshAt(1500) && !empty.freshAt(1501) && !empty.freshAt(-1),
                "Stale and backwards-clock display rejected");
        f.at(1000);
        String challenge = f.hello(0);
        check(snap(f).stage == WAITING, "HELLO does not change display enrollment");
        f.engine.process(f.peers[0], MultiDeviceChecks.beat(f.keys[1], f.ids[0], challenge, 1), f.now);
        f.evaluate();
        check(snap(f).enrolledCount == 0, "Forged packet cannot enroll UI row");
        f.engine.process(f.peers[0], MultiDeviceChecks.beat(f.keys[0], f.ids[0], challenge, 1), f.now);
        f.evaluate();
        LiveSessionSnapshot first = snap(f);
        check(first.stage == DISCOVERING && first.stageRemainingSeconds(f.now) == 10 &&
                first.enrolledCount == 1 && first.activeCount == 1, "First verified heartbeat starts exact discovery countdown");
        check(first.devices.get(0).presence == LiveSessionSnapshot.Presence.ACTIVE &&
                first.devices.get(1).presence == NOT_ENROLLED, "Active and not-enrolled remain distinct");
        check(first.secondsSinceVerified(first.devices.get(0)) == 0, "Just verified age");
        f.at(11000);
        LiveSessionSnapshot grace = snap(f);
        check(grace.stage == GRACE && grace.stageRemainingSeconds(f.now) == 20 &&
                grace.devices.get(0).presence == QUIET && grace.activeCount == 0, "Exact silence boundary starts full grace");
        check(grace.secondsSinceVerified(grace.devices.get(0)) == 10, "Quiet row retains verified age");
        check(first.devices.get(0).presence == LiveSessionSnapshot.Presence.ACTIVE &&
                first.activeCount == 1 && empty.enrolledCount == 0, "Published snapshots never mutate");
        boolean immutable = false;
        try { grace.devices.clear(); } catch (UnsupportedOperationException e) { immutable = true; }
        check(immutable, "No mutable inventory exposed");
        f.at(30999);
        check(snap(f).stage == GRACE && snap(f).stageRemainingSeconds(f.now) == 1 && !f.recommended(),
                "Countdown cannot create early eligibility");
        f.at(31000);
        check(snap(f).stage == ELIGIBLE && f.recommended() && snap(f).stageDeadline == -1,
                "Eligible display comes only from existing evaluated decision");
        f.at(32000); f.verify(1);
        LiveSessionSnapshot second = snap(f);
        check(second.stage == LiveSessionSnapshot.Stage.ACTIVE && second.enrolledCount == 2 &&
                second.activeCount == 1 && !f.recommended(), "Late enrollment clears eligibility");
        check(second.deadline == first.deadline && second.remainingSeconds(f.now) == 268,
                "Late join cannot reset session deadline");
        f.at(42000);
        check(snap(f).stage == GRACE && snap(f).stageRemainingSeconds(f.now) == 20,
                "New absence starts fresh full grace");
        f.at(43000); f.verify(2);
        check(snap(f).enrolledCount == 3 && snap(f).stage == LiveSessionSnapshot.Stage.ACTIVE &&
                snap(f).stageDeadline == -1, "Third device cancels countdown");
        f.at(300000);
        check(snap(f).stage == UNAVAILABLE && !snap(f).freshAt(f.now) &&
                snap(f).devices.stream().allMatch(d -> d.presence == UNKNOWN), "Expired session never shows current presence");
        SessionEnrollmentChecks.Fixture stale = new SessionEnrollmentChecks.Fixture();
        stale.verify(0);
        stale.now = 3001; stale.evaluate();
        check(snap(stale).stage == UNAVAILABLE && !snap(stale).freshAt(stale.now) && !stale.recommended(), "Receiver terminal evidence fails closed");
        SessionEnrollmentChecks.Fixture shortRun = new SessionEnrollmentChecks.Fixture(6000);
        shortRun.at(1000); shortRun.verify(0);
        check(snap(shortRun).stageRemainingSeconds(1000) == 5, "Countdown clipped to original session deadline");
        check(LiveSessionSnapshot.formatSeconds(0).equals("00:00") &&
                LiveSessionSnapshot.formatSeconds(65).equals("01:05") &&
                LiveSessionSnapshot.formatSeconds(3600).equals("1:00:00"), "Minute and extended-session timer formatting");

        // Real worker publishes paired text + DTO on its own thread; prior Progress lambda remains supported.
        MultiDeviceMonitor worker = new MultiDeviceMonitor(true, true, 5, DecisionMonitor.Timing.DEFAULT, true);
        AtomicReference<LiveSessionSnapshot> emitted = new AtomicReference<>();
        AtomicReference<String> wireText = new AtomicReference<>("");
        AtomicReference<String> result = new AtomicReference<>("");
        AtomicLong clock = new AtomicLong(1000);
        InetAddress local = InetAddress.getLoopbackAddress();
        SecretKey key = MultiDeviceChecks.key((byte) 12);
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(local, 45679); socket.setSoTimeout(3000);
            Thread t = new Thread(() -> {
                try {
                    result.set(worker.listen(Map.of("laptop01", key), clock::get,
                        new MultiDeviceMonitor.Progress() {
                            public void show(String message) { throw new AssertionError("Expected paired callback"); }
                            public void show(String message, LiveSessionSnapshot snapshot) {
                                wireText.set(message);
                                emitted.set(snapshot);
                            }
                        }, local, 61000));
                } catch (Exception e) { result.set("ERROR " + e); }
            });
            t.start();
            try {
                SessionEnrollmentWorkerChecks.await(() -> emitted.get() != null, "typed callback");
                check(emitted.get().stage == WAITING && wireText.get().contains("first verified"),
                        "Worker pairs typed waiting snapshot with existing text");
                SessionEnrollmentWorkerChecks.authenticate(socket,key,"laptop01","00000000000000000000000000000001");
                // Keep advancing in bounded small steps so scheduling order cannot hide
                // the first authenticated packet behind an already-published sample.
                for (int i=0; i<25 && emitted.get().enrolledCount == 0; i++) {
                    clock.addAndGet(250); SessionEnrollmentWorkerChecks.send(socket,"x");
                    Thread.sleep(15);
                }
                SessionEnrollmentWorkerChecks.await(() -> emitted.get().enrolledCount == 1, "typed authentication");
                check(emitted.get().stage == DISCOVERING && emitted.get().deadline == 61000 &&
                        wireText.get().contains("Session participants: 1 / 1"), "Worker snapshot tracks real authenticated enrollment");
            } finally { worker.stop(); t.join(3000); }
            check(!t.isAlive() && worker.offer(clock.get()) == null, "Stop releases worker and revokes ticket");
        }
        System.out.println("All " + count + " live display assertions passed.");
    }
}
