package dev.smarthotspot.lab;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/** Standalone JVM tests; all keys are synthetic, never real credentials. */
public final class MultiDeviceChecks {
    private static int count;
    private static void check(boolean pass, String label) {
        if (!pass) throw new AssertionError(label);
        System.out.println("PASS " + (++count) + " " + label);
    }
    static SecretKey key(byte fill) {
        byte[] b = new byte[32]; Arrays.fill(b, fill);
        return new SecretKeySpec(b, "HmacSHA256");
    }
    static String signed(SecretKey key, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256"); mac.init(key);
        return body + "|" + MultiDeviceMonitor.hex(mac.doFinal(body.getBytes(StandardCharsets.US_ASCII)));
    }
    static String hello(MultiDeviceMonitor.Engine e, SocketAddress p, SecretKey key,
                        String id, String clientNonce, long now) throws Exception {
        return e.process(p, signed(key, "TGHELLO1|" + id + "|" + clientNonce), now);
    }
    static String challenge(String reply, SecretKey key, String id, String nonce) throws Exception {
        String[] f = reply.split("\\|");
        String body = "TGCHALLENGE1|" + id + "|" + nonce + "|" + f[3];
        if (!reply.equals(signed(key, body))) throw new AssertionError("Challenge tag or identity mismatch");
        return f[3];
    }
    static String beat(SecretKey key, String id, String challenge, int seq) throws Exception {
        return signed(key, "TG1|" + id + "|" + challenge + "|" + seq);
    }

    public static void main(String[] args) throws Exception {
        SecretKey a=key((byte)0x41), b=key((byte)0x42);
        Map<String,SecretKey> keys = Map.of("laptop01",a,"laptop02",b);
        MultiDeviceMonitor.Engine e = new MultiDeviceMonitor.Engine(keys);
        var one=e.trackers.get("laptop01"); var two=e.trackers.get("laptop02");
        SocketAddress p1=new InetSocketAddress(InetAddress.getLoopbackAddress(),30001);
        SocketAddress p2=new InetSocketAddress(InetAddress.getLoopbackAddress(),30002);
        String n="00000000000000000000000000000001", m="00000000000000000000000000000002";
        check(one.state(0).equals("Waiting") && two.state(0).equals("Waiting"),"Both start waiting");
        check(hello(e,p1,b,"laptop01",n,1000)==null && one.verified==0,"Wrong key cannot open laptop01 session");
        check(hello(e,p1,a,"phone01",n,1000)==null && e.unknown==1 && e.trackers.size()==2,"Unregistered identity allocates no state");
        String c1=challenge(hello(e,p1,a,"laptop01",n,1000),a,"laptop01",n);
        check(one.verified==0 && one.state(1000).equals("Waiting"),"Authenticated hello is not presence");
        String p=beat(a,"laptop01",c1,1);
        e.process(p2,p,1100);
        check(one.verified==0,"Wrong socket endpoint rejected");
        e.process(p1,p,1100);
        check(one.verified==1 && one.sessions==1 && one.state(1100).equals("Active"),"First authenticated laptop01 heartbeat");
        e.process(p1,p,1200);
        check(one.verified==1 && one.lastSeen==1100,"Replay cannot refresh presence");
        e.process(p1,beat(a,"laptop02",c1,2),1250);
        check(two.verified==0 && two.state(1250).equals("Waiting"),"Cross-device heartbeat rejected");
        String c2=challenge(hello(e,p2,b,"laptop02",m,2000),b,"laptop02",m);
        check(!c1.equals(c2),"Independent challenges");
        e.process(p2,beat(a,"laptop02",c2,1),2100);
        check(two.verified==0,"Wrong key with valid challenge rejected");
        e.process(p2,beat(b,"laptop02",c2,1),2100);
        check(two.verified==1 && two.sessions==1 && one.verified==1,"Independent authenticated counters");
        e.process(p2,beat(b,"laptop02",c2,2),9000);
        check(one.state(10999).equals("Active") && one.state(11100).equals("Quiet") &&
                two.state(11100).equals("Active"),"One device quiet, other still active");
        e.process(p1,beat(a,"laptop01",c1,2),11100);
        check(one.verified==1,"Quiet expired session cannot recover without fresh challenge");
        String r1=challenge(hello(e,p1,a,"laptop01",n,11200),a,"laptop01",n);
        e.process(p1,beat(a,"laptop01",r1,1),11300);
        check(one.state(11300).equals("Active") && one.sessions==2 && two.verified==2,"Recovery with independent new session");
        e.process(p1,beat(a,"laptop01",c1,5),11400);
        check(one.verified==2,"Old session cannot overwrite recovered session");
        String r2=challenge(hello(e,p2,b,"laptop02",n,11500),b,"laptop02",n);
        e.process(p2,beat(b,"laptop02",c2,3),11600);
        check(two.verified==3 && two.sessions==1,"Pending hello does not reset current session");
        e.process(p2,beat(b,"laptop02",r2,1),11700);
        check(two.verified==4 && two.sessions==2,"Renewed session accepts first authenticated heartbeat");
        String stale=challenge(hello(e,p1,a,"laptop01",m,11800),a,"laptop01",m);
        e.process(p1,beat(a,"laptop01",stale,1),15800);
        check(one.verified==2,"Pending challenge expires after four seconds");
        String forged=beat(a,"laptop01",r1,2);
        forged=forged.substring(0,forged.length()-1)+(forged.endsWith("0")?"1":"0");
        e.process(p1,forged,15900);
        check(one.verified==2 && one.lastSeen==11300,"Invalid tag cannot refresh presence");
        e.process(p1,beat(a,"laptop01",r1,2),15950);
        check(one.verified==3,"Invalid tag did not advance sequence");
        e.process(p1,"X".repeat(256),16000);
        check(e.unknown==2,"Oversized packet rejected");
        check(one.state(15949).equals("Unknown"),"Clock regression is unknown");
        check(one.state(25950).equals("Quiet") && two.state(25950).equals("Quiet"),"Both quiet independently");
        check(e.status(26000,300000).contains("Quiet - laptop01") &&
                e.status(26000,300000).contains("Quiet - laptop02"),"Independent UI status");
        if(args.length>0) { loopback(args[0], keys, false); loopback(args[0], keys, true); }
        System.out.println("All " + count + " assertions passed.");
    }

    static void loopback(String sender, Map<String,SecretKey> keys, boolean preview) throws Exception {
        MultiDeviceMonitor monitor=new MultiDeviceMonitor(preview);
        AtomicReference<String> status=new AtomicReference<>("");
        AtomicReference<String> result=new AtomicReference<>("");
        Thread worker=new Thread(()-> {
            try { result.set(monitor.listen(keys,()->System.nanoTime()/1000000L,status::set,InetAddress.getByName("127.0.0.1"))); }
            catch(Exception ex) { result.set("ERROR: "+ex); }
        });
        worker.start();
        Process a=null,b=null;
        try {
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(!status.get().contains("Listening") && System.nanoTime()<deadline && worker.isAlive()) Thread.sleep(50);
            check(status.get().contains("Listening"),"Real UDP loopback listener ready (preview=" + preview + ")");
            if(preview) check(status.get().contains("waiting for every monitored device"),"Live preview waits for every device");
            a=new ProcessBuilder(sender,"--monitor","laptop01","127.0.0.1","127.0.0.1")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            b=new ProcessBuilder(sender,"--monitor","laptop02","127.0.0.1","127.0.0.1")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
            while(!(status.get().contains("Active - laptop01") && status.get().contains("Active - laptop02"))
                    && System.nanoTime()<deadline && worker.isAlive() && a.isAlive() && b.isAlive()) Thread.sleep(50);
            check(status.get().contains("Active - laptop01") && status.get().contains("Active - laptop02"),
                    "Two separate C++ senders authenticated over real UDP (preview=" + preview + ")");
            if(preview) check(status.get().contains("at least one monitored device is Active"),"Live decision keeps hotspot on with active devices");
        } finally {
            if(a!=null) a.destroyForcibly();
            if(b!=null) b.destroyForcibly();
            monitor.stop();
            worker.join(3000);
        }
        check(!worker.isAlive() && result.get().startsWith("Stopped"),"Stop closes live receiver");
        try(DatagramSocket udp=new DatagramSocket(null)) {
            udp.setReuseAddress(false);
            udp.bind(new InetSocketAddress("127.0.0.1",MultiDeviceMonitor.PORT));
            check(udp.isBound(),"UDP port released after stop");
        }
    }
}
