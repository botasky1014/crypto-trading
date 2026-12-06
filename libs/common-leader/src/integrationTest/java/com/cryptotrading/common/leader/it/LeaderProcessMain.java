package com.cryptotrading.common.leader.it;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

/** Runs the test application in its own JVM, so a test can kill it like a crashed instance (kill -9). */
public final class LeaderProcessMain {

    private LeaderProcessMain() {}

    public static void main(String[] args) {
        new SpringApplicationBuilder(LeaderTestApplication.class)
                .web(WebApplicationType.NONE)
                .run(args);
    }
}
