package dev.smarthotspot.lab;

public final class ConsumerRecommendationChecks {
    private static int assertions;
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        assertions++;
        System.out.println("PASS " + assertions + " " + message);
    }
    public static void main(String[] args) {
        Object ticket1 = new Object(), ticket2 = new Object();
        var none = ConsumerRecommendationPolicy.Alert.NONE;
        var show = ConsumerRecommendationPolicy.Alert.SHOW;
        var withdraw = ConsumerRecommendationPolicy.Alert.WITHDRAW;
        check(ConsumerRecommendationPolicy.transition(false, null, null) == none, "No alert without evidence");
        check(ConsumerRecommendationPolicy.transition(false, null, ticket1) == show, "New recommendation alerts");
        check(ConsumerRecommendationPolicy.transition(false, ticket1, ticket1) == none, "Same ticket does not repeat alert");
        check(ConsumerRecommendationPolicy.transition(false, ticket1, null) == withdraw, "Recovery/expiry withdraws alert");
        check(ConsumerRecommendationPolicy.transition(false, null, ticket2) == show, "Fresh recommendation alerts again");
        check(ConsumerRecommendationPolicy.transition(false, ticket1, ticket2) == show, "Changed ticket replaces alert");
        check(ConsumerRecommendationPolicy.transition(true, null, ticket1) == none, "Safe preview never alerts");
        check(ConsumerRecommendationPolicy.transition(true, ticket1, ticket2) == withdraw, "Preview cannot retain a prior alert");
        for (int mask = 0; mask < 32; mask++) {
            boolean running = (mask & 1) != 0, preview = (mask & 2) != 0,
                    live = (mask & 4) != 0, visible = (mask & 8) != 0, unlocked = (mask & 16) != 0;
            check(ConsumerRecommendationPolicy.mayOpenSettings(running, preview, live, visible, unlocked)
                    == (mask == 29), "User-operated settings gate " + mask);
        }
        System.out.println("All " + assertions + " consumer policy assertions passed.");
    }
}
