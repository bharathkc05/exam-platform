package com.examplatform.shared.outbox;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.postgresql.PGConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Wakes the relay on PostgreSQL {@code NOTIFY outbox_new} (fired by the outbox insert trigger), falling back
 * to a poll every {@code app.outbox.poll-interval} (AD-2). Uses one dedicated connection outside the Hikari
 * pool, because LISTEN is bound to a session that must stay open.
 */
@Component
class OutboxNotificationLoop implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(OutboxNotificationLoop.class);
    private static final String CHANNEL = "outbox_new";
    private static final Duration RECONNECT_DELAY = Duration.ofSeconds(2);

    private final OutboxRelay relay;
    private final OutboxProperties props;
    private final String url;
    private final String username;
    private final String password;

    private volatile boolean running;
    private Thread worker;

    OutboxNotificationLoop(OutboxRelay relay, OutboxProperties props,
                           @Value("${spring.datasource.url}") String url,
                           @Value("${spring.datasource.username}") String username,
                           @Value("${spring.datasource.password}") String password) {
        this.relay = relay;
        this.props = props;
        this.url = url;
        this.username = username;
        this.password = password;
    }

    @Override
    public void start() {
        if (!props.relayEnabled()) {
            log.info("Outbox relay disabled on this node");
            return;
        }
        running = true;
        worker = Thread.ofPlatform().name("outbox-relay").daemon(true).start(this::run);
    }

    @Override
    public void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        // Start after the Kafka producer and datasource are ready; stop before them.
        return Integer.MAX_VALUE - 100;
    }

    private void run() {
        int pollMillis = Math.toIntExact(props.pollInterval().toMillis());
        while (running) {
            try (Connection connection = DriverManager.getConnection(url, username, password)) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("LISTEN " + CHANNEL);
                }
                PGConnection pg = connection.unwrap(PGConnection.class);
                while (running) {
                    relay.drainIfLeader();
                    // Blocks until a NOTIFY arrives or the poll interval elapses; either way we drain again.
                    pg.getNotifications(pollMillis);
                }
            } catch (SQLException e) {
                if (running) {
                    log.warn("Outbox LISTEN connection failed; reconnecting in {}", RECONNECT_DELAY, e);
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(RECONNECT_DELAY.toMillis()));
                }
            } catch (RuntimeException e) {
                log.error("Outbox relay iteration failed", e);
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(pollMillis));
            }
        }
    }
}
