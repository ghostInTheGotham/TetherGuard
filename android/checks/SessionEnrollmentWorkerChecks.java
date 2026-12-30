package dev.smarthotspot.lab;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import javax.crypto.SecretKey;

/** Actual loopback receiver, HMAC packet exchange, deterministic time. */
public final class SessionEnrollmentWorkerChecks {
    private static int count;
    static void check(boolean ok,String label) {
        if(!ok) throw new AssertionError(label);
        System.out.println("PASS " + (++count) + " " + label);
    }
    static void await(BooleanSupplier condition,String label) throws Exception {
        long end=System.nanoTime()+3_000_000_000L;
        while(!condition.getAsBoolean() && System.nanoTime()<end) Thread.sleep(5);
        if(!condition.getAsBoolean()) throw new AssertionError("Timeout: "+label);
    }
    static void send(DatagramSocket s,String wire) throws Exception {
        byte[] data=wire.getBytes(StandardCharsets.US_ASCII);
        s.send(new DatagramPacket(data,data.length));
    }
    static void authenticate(DatagramSocket s,SecretKey key,String id,String nonce) throws Exception {
        send(s,MultiDeviceChecks.signed(key,"TGHELLO1|"+id+"|"+nonce));
        byte[] data=new byte[256]; DatagramPacket p=new DatagramPacket(data,data.length);
        s.receive(p);
        String challenge=MultiDeviceChecks.challenge(new String(data,0,p.getLength(),StandardCharsets.US_ASCII),key,id,nonce);
        send(s,MultiDeviceChecks.beat(key,id,challenge,1));
    }
    public static void main(String[] args) throws Exception {
        long deadline=81000;
        AtomicLong time=new AtomicLong(1000);
        AtomicReference<String> status=new AtomicReference<>("");
        AtomicReference<String> result=new AtomicReference<>("");
        MultiDeviceMonitor worker=new MultiDeviceMonitor(true,false,5,DecisionMonitor.Timing.DEFAULT,true);
        InetAddress local=InetAddress.getLoopbackAddress();
        SecretKey k1=MultiDeviceChecks.key((byte)1),k2=MultiDeviceChecks.key((byte)2),k3=MultiDeviceChecks.key((byte)3);
        try(DatagramSocket one=new DatagramSocket(); DatagramSocket two=new DatagramSocket(); DatagramSocket three=new DatagramSocket()) {
            for(DatagramSocket s:new DatagramSocket[]{one,two,three}) { s.connect(local,45679); s.setSoTimeout(3000); }
            Thread thread=new Thread(()->{
                try { result.set(worker.listen(Map.of("laptop01",k1,"laptop02",k2,"laptop3",k3),time::get,status::set,local,deadline)); }
                catch(Exception e){result.set("ERROR "+e);}
            });
            thread.start();
            try {
                await(()->status.get().contains("Listening on UDP"),"listener ready");
                check(status.get().contains("first verified trusted heartbeat"),"Socket starts waiting with no participants");
                authenticate(one,k1,"laptop01","00000000000000000000000000000001");
                tick(time,status,one,deadline);
                check(status.get().contains("Discovering trusted devices") && status.get().contains("Session participants: 1 / 3"),"One real UDP identity enrolls");
                while(time.get()<33000) tick(time,status,one,deadline);
                check(status.get().contains("DRY RUN - shutdown recommended"),"Offline other identities do not block dry-run recommendation");
                authenticate(two,k2,"laptop02","00000000000000000000000000000002");
                tick(time,status,one,deadline);
                check(status.get().contains("Session participants: 2 / 3") && status.get().contains("at least one enrolled"),"Late real UDP heartbeat clears recommendation");
                while(time.get()<47000) tick(time,status,one,deadline);
                check(status.get().contains("Grace period"),"Late laptop02 quiet; fresh grace");
                authenticate(three,k3,"laptop3","00000000000000000000000000000003");
                tick(time,status,one,deadline);
                check(status.get().contains("Session participants: 3 / 3") && status.get().contains("at least one enrolled"),"Third device joins during grace and clears it");
                check(worker.offer(time.get())==null && worker.claim(null,time.get())==null,"Worker never authorizes action");
                while(time.get()<deadline-1000) tick(time,status,one,deadline);
                check(status.get().contains("DRY RUN - shutdown recommended"),"New full grace completes only after last enrolled device quiet");
                time.set(deadline);send(one,"x");
                await(()->!thread.isAlive(),"deadline closed receiver");
                check(result.get().contains("deadline reached"),"Original deadline closes receiver");
            } finally {
                worker.stop(); thread.join(3000);
                check(!thread.isAlive(),"Receiver thread terminated");
            }
        }
        try(DatagramSocket probe=new DatagramSocket(null)){probe.bind(new InetSocketAddress(local,45679));check(probe.isBound(),"UDP port released");}
        System.out.println("All "+count+" enrollment worker assertions passed.");
    }
    static void tick(AtomicLong time,AtomicReference<String> status,DatagramSocket wake,long deadline)throws Exception {
        long t=time.addAndGet(1000); send(wake,"x");
        String marker="• "+((deadline-t+999)/1000)+" s left";
        await(()->status.get().contains(marker),"fresh sample "+marker);
    }
}
