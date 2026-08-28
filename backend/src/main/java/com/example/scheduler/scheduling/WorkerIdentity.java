package com.example.scheduler.scheduling;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * A stable identity for this replica, recorded on every execution it claims.
 *
 * <p>Worth the few lines: when a run fails at 2am, the first question is "which
 * instance was it on", and in a two-replica compose stack the answer is visible
 * in the console rather than only in the logs.
 */
@Component
public class WorkerIdentity {

    private final String id;

    public WorkerIdentity() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException ex) {
            host = "unknown-host";
        }
        // The suffix distinguishes two replicas that share a hostname, which
        // happens in some container runtimes.
        this.id = host + "/" + UUID.randomUUID().toString().substring(0, 8);
    }

    public String id() {
        return id;
    }
}
