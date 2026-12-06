package com.cryptotrading.common.leader;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.UUID;

/**
 * This instance in the election.
 *
 * @param clientId client id of the JDBC lock (column {@code INT_LOCK.CLIENT_ID}, a UUID)
 * @param description {@code <host>:<pid>/<clientId>}, stored in {@code leader_epoch.leader_id} for operators
 */
public record LeaderIdentity(String clientId, String description) {

    public static LeaderIdentity create() {
        String clientId = UUID.randomUUID().toString();
        return new LeaderIdentity(
                clientId, host() + ":" + ProcessHandle.current().pid() + "/" + clientId);
    }

    private static String host() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return "unknown-host";
        }
    }
}
