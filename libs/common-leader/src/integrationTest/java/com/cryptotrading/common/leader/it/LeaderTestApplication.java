package com.cryptotrading.common.leader.it;

import com.cryptotrading.common.leader.LeaderGrantedEvent;
import com.cryptotrading.common.leader.LeaderRevokedEvent;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * A service with common-leader: records its leader events with the time they arrived. In its own package, like a
 * service: scanning the library's package would pick up the nested configurations of its auto-configuration as
 * ordinary configurations, before the DataSource exists.
 */
@SpringBootApplication
public class LeaderTestApplication {

    /** One leader event and when it was received. */
    public record Received(Object event, Instant at) {}

    @Component
    public static class EventRecorder {

        final List<Received> events = new CopyOnWriteArrayList<>();

        @EventListener
        void onGranted(LeaderGrantedEvent event) {
            events.add(new Received(event, Instant.now()));
            // Read by the parent test when this application runs in its own process.
            System.out.println("LEADER-GRANTED " + event.epoch());
        }

        @EventListener
        void onRevoked(LeaderRevokedEvent event) {
            events.add(new Received(event, Instant.now()));
        }
    }
}
