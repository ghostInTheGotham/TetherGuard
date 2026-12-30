package dev.smarthotspot.lab;

import java.net.*;
import java.util.*;
import javax.crypto.SecretKey;

/** 17.3B: real HMAC exchanges, synthetic time; no system hotspot operations. */
public final class SessionEnrollmentChecks {
    private static int assertions;
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        System.out.println("PASS " + (++assertions) + " " + label);
    }
    static final class Fixture {
        final SecretKey[] keys = {MultiDeviceChecks.key((byte) 11),
                MultiDeviceChecks.key((byte) 22), MultiDeviceChecks.key((byte) 33)};
        final String[] ids = {"laptop01", "laptop02", "laptop3"};
        final SocketAddress[] peers = {new InetSocketAddress("127.0.0.1", 41001),
                new InetSocketAddress("127.0.0.1", 41002), new InetSocketAddress("127.0.0.1", 41003)};
        final MultiDeviceMonitor.Engine engine;
        final MultiDeviceMonitor.DecisionPreview decision;
        long now;
        String state;
        int nonce;
        Fixture(long deadline) throws Exception {
            Map<String, SecretKey> inventory = new TreeMap<>();
            for (int i=0;i<ids.length;i++) inventory.put(ids[i], keys[i]);
            engine = new MultiDeviceMonitor.Engine(inventory);
            decision = new MultiDeviceMonitor.DecisionPreview(engine, 0, deadline, true);
            evaluate();
        }
        Fixture() throws Exception { this(300000); }
        void evaluate() { state = decision.evaluate(now); }
        void at(long target) {
            if (target < now) throw new AssertionError("Time backwards");
            while (now < target) { now = Math.min(target, now+250); evaluate(); }
        }
        String hello(int i) throws Exception {
            String n = String.format("%032x", ++nonce);
            String reply = MultiDeviceChecks.hello(engine, peers[i], keys[i], ids[i], n, now);
            String challenge = MultiDeviceChecks.challenge(reply, keys[i], ids[i], n);
            evaluate();
            return challenge;
        }
        String verify(int i) throws Exception {
            String beat = MultiDeviceChecks.beat(keys[i], ids[i], hello(i), 1);
            engine.process(peers[i], beat, now);
            evaluate();
            return beat;
        }
        boolean waiting() { return state.contains("first verified trusted heartbeat"); }
        boolean discovering() { return state.contains("Discovering trusted devices"); }
        boolean active() { return state.contains("at least one enrolled trusted device is Active"); }
        boolean grace() { return state.contains("Grace period"); }
        boolean recommended() { return decision.recommended(); }
    }
    public static void main(String[] args) throws Exception {
        Fixture f = new Fixture();
        f.at(60000);
        check(f.waiting() && !f.recommended(), "Zero verified devices never recommend, even after 60 s");
        String challenge = f.hello(0);
        check(f.waiting(), "Authenticated HELLO does not enroll a device");
        f.engine.process(f.peers[0], MultiDeviceChecks.beat(f.keys[1], f.ids[0], challenge, 1), f.now);
        f.evaluate();
        check(f.waiting(), "Wrong-key heartbeat does not start discovery");
        String beat = MultiDeviceChecks.beat(f.keys[0], f.ids[0], challenge, 1);
        f.engine.process(f.peers[0], beat, f.now); f.evaluate();
        check(f.discovering() && f.state.contains("10 s left"), "First verified heartbeat starts ten-second discovery");
        check(f.engine.status(f.now, 240000, true).contains("Session participants: 1 / 3"), "One enrolled of three saved");
        check(f.engine.status(f.now, 240000, true).contains("Not yet enrolled - laptop02"), "Offline paired identity shown separately");
        f.at(69999);
        check(f.discovering() && !f.recommended(), "Discovery does not recommend even just before expiry");
        f.at(70000);
        check(f.grace() && f.state.contains("20 s left"), "Discovery complete; one enrolled quiet device starts full grace");
        f.at(89999);
        check(f.grace() && !f.recommended(), "No recommendation one ms early");
        f.at(90000);
        check(f.recommended(), "Only laptop01 verified; recommendation after silence plus grace");
        f.engine.process(f.peers[0], beat, f.now); f.evaluate();
        check(f.recommended(), "Replayed heartbeat cannot cancel recommendation");
        f.engine.process(f.peers[1], "TG1|phone99|bad|1|bad", f.now); f.evaluate();
        check(f.recommended(), "Unknown sender cannot enroll or withdraw recommendation");
        f.at(90500);
        String lateChallenge = f.hello(1);
        check(f.recommended(), "Late HELLO alone cannot cancel");
        f.engine.process(f.peers[1], MultiDeviceChecks.beat(f.keys[0], f.ids[1], lateChallenge, 1), f.now);
        f.evaluate();
        check(f.recommended(), "Forged late heartbeat does not cancel");
        f.engine.process(f.peers[1], MultiDeviceChecks.beat(f.keys[1], f.ids[1], lateChallenge, 1), f.now);
        f.evaluate();
        check(f.active() && !f.recommended(), "Late trusted laptop02 joins and immediately withdraws recommendation");
        check(f.engine.status(f.now, 209500, true).contains("Session participants: 2 / 3"), "Late enrollment increases participant count");
        f.at(100499);
        check(f.active(), "Late device keeps hotspot ON until its own silence threshold");
        f.at(100500);
        check(f.grace() && f.state.contains("20 s left"), "Late device absence begins completely fresh grace");
        f.at(105000); f.verify(2);
        check(f.active(), "Third device first verifies during grace and cancels it");
        check(f.engine.status(f.now, 195000, true).contains("Session participants: 3 / 3"), "Third late identity remains enrolled");
        f.at(120500);
        check(f.grace() && !f.recommended(), "First old recommendation time does not survive late enrollment");
        f.at(135000);
        check(f.recommended(), "All enrolled quiet for full thresholds; new recommendation");

        Fixture g = new Fixture();
        g.at(1000); g.verify(0); g.at(6000); g.verify(1);
        check(g.discovering(), "Second identity within window joins without restarting discovery");
        g.at(11000);
        check(g.active(), "Original discovery endpoint retained; second active device keeps hotspot on");
        g.at(16000);
        check(g.grace(), "Grace starts only when last enrolled identity is quiet");
        g.at(36000);
        check(g.recommended(), "Never-enrolled third identity does not block");
        g.verify(0);
        check(g.active(), "Previously enrolled device recovery withdraws recommendation");

        Fixture d = new Fixture(31000);
        d.at(1000); d.verify(0);
        d.at(30999); check(d.grace() && !d.recommended(), "Grace pending until absolute deadline");
        d.at(31000); check(d.state.contains("Session expired") && !d.recommended(), "Session expiry wins over simultaneous recommendation");
        d.verify(1); check(!d.recommended() && d.state.contains("Session expired"), "Late packets cannot revive expired decision");
        Fixture stale = new Fixture(); stale.at(1000); stale.verify(0);
        check(stale.decision.evaluate(4001).contains("Unknown") && !stale.recommended(), "Stale receiver tick fails closed");
        Fixture fresh = new Fixture(); fresh.at(100000);
        check(fresh.waiting(), "New session restores neither participants nor authorization");
        MultiDeviceMonitor dry = new MultiDeviceMonitor(true,false,5,DecisionMonitor.Timing.DEFAULT,true);
        check(dry.offer(0)==null && dry.claim(null,0)==null, "Dry-run mode never grants shutdown authority");
        boolean refused=false;
        try { new MultiDeviceMonitor(false,false,5,DecisionMonitor.Timing.DEFAULT,true); }
        catch (IllegalArgumentException e) { refused=true; }
        check(refused,"Enrollment is rejected for non-decision receiver");
        System.out.println("All " + assertions + " enrollment assertions passed.");
    }
}
