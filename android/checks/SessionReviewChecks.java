package dev.smarthotspot.lab;

import java.net.*;
import java.util.Map;
import java.util.concurrent.atomic.*;
import javax.crypto.SecretKey;
import static dev.smarthotspot.lab.SessionEnrollmentWorkerChecks.*;

/** Live loopback: late trusted enrollment revokes unclaimed and claimed review evidence. */
public final class SessionReviewChecks {
    public static void main(String[] args) throws Exception {
        long deadline=110000;
        AtomicLong time=new AtomicLong(1000);
        AtomicReference<String> status=new AtomicReference<>("");
        AtomicReference<String> result=new AtomicReference<>("");
        MultiDeviceMonitor worker=new MultiDeviceMonitor(true,true,5,DecisionMonitor.Timing.DEFAULT,true);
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
                check(worker.offer(time.get())==null,"No review offer with zero participants");
                authenticate(one,k1,"laptop01","00000000000000000000000000000001");
                tick(time,status,one,deadline);
                check(status.get().contains("Discovering trusted devices") && worker.offer(time.get())==null,"No ticket during discovery");
                while(time.get()<22000) tick(time,status,one,deadline);
                check(status.get().contains("Grace period") && worker.offer(time.get())==null,"No ticket during grace");
                while(time.get()<33000) tick(time,status,one,deadline);
                await(()->worker.offer(time.get())!=null,"First recommendation ticket");
                var first=worker.offer(time.get());
                check(first!=null && status.get().contains("Session participants: 1 / 3"),"Recommendation with one enrolled identity");
                // No action is claimed. Another saved device arrives for the first time.
                authenticate(two,k2,"laptop02","00000000000000000000000000000002");
                tick(time,status,one,deadline);
                await(()->status.get().contains("Session participants: 2 / 3") && status.get().contains("at least one enrolled"),"Late second participant");
                check(worker.offer(time.get())==null,"Late enrollment withdraws review offer");
                check(worker.claim(first,time.get())==null,"Old dialog cannot claim withdrawn ticket");
                while(time.get()<66000) tick(time,status,one,deadline);
                await(()->worker.offer(time.get())!=null,"Fresh recommendation ticket");
                var second=worker.offer(time.get());
                check(second!=null && second!=first,"Full fresh absence issues a different ticket");
                check(worker.claim(first,time.get())==null,"Old ticket rejected even during a later recommendation");
                // Exactly one explicit claim. No Android UI or click is performed by this test.
                final AtomicReference<DecisionMonitor.ShutdownLease> leaseRef=new AtomicReference<>();
                await(()->{var lease=worker.claim(second,time.get());if(lease!=null)leaseRef.set(lease);return leaseRef.get()!=null;},"Claim fresh ticket");
                var lease=leaseRef.get();
                await(()->lease.isValid(time.get()),"Lease initially valid");
                check(worker.claim(second,time.get())==null && worker.offer(time.get())==null,"One-use claim only");
                // Another identity first authenticates after the confirm/claim boundary.
                authenticate(three,k3,"laptop3","00000000000000000000000000000003");
                tick(time,status,one,deadline);
                await(()->status.get().contains("Session participants: 3 / 3") && status.get().contains("at least one enrolled"),"Late third participant");
                check(!lease.isValid(time.get()),"Late trusted enrollment revokes a claimed lease");
                while(time.get()<99000) tick(time,status,one,deadline);
                check(status.get().contains("Shutdown recommended") && !lease.isValid(time.get()),"Old claimed lease cannot revive after fresh grace");
                check(worker.offer(time.get())==null && worker.claim(second,time.get())==null,"No retry authorized after one claim");
                while(time.get()<deadline-1000) tick(time,status,one,deadline);
                time.set(deadline);send(one,"x");
                await(()->!thread.isAlive(),"deadline closes worker");
                check(result.get().contains("deadline reached") && !lease.isValid(time.get()),"Original deadline retained; no valid lease");
                lease.close();
            } finally {
                worker.stop();thread.join(3000);
                check(!thread.isAlive(),"Worker closed");
            }
        }
        try(DatagramSocket s=new DatagramSocket(null)){s.bind(new InetSocketAddress(local,45679));check(s.isBound(),"UDP port released");}
        System.out.println("All 15 session-review assertions passed.");
    }
}
