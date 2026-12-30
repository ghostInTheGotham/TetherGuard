package dev.smarthotspot.lab;

/**
 * Consumer notification transition policy. Tickets are opaque recommendations,
 * not permission to do anything to the hotspot. A preview never creates an alert.
 */
final class ConsumerRecommendationPolicy {
    enum Alert { NONE, SHOW, WITHDRAW }

    static boolean mayOpenSettings(boolean running, boolean preview, boolean liveRecommendation,
                                   boolean visible, boolean unlocked) {
        return running && !preview && liveRecommendation && visible && unlocked;
    }

    static Alert transition(boolean preview, Object previous, Object current) {
        if (preview || current == null) {
            return previous == null ? Alert.NONE : Alert.WITHDRAW;
        }
        return previous == current ? Alert.NONE : Alert.SHOW;
    }
}
