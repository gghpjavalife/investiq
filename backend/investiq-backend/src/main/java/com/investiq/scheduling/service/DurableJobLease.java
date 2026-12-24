package com.investiq.scheduling.service;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class DurableJobLease implements AutoCloseable {
    private static final ScheduledExecutorService HEARTBEATS =
        Executors.newSingleThreadScheduledExecutor(new DaemonThreadFactory());

    private static final class DaemonThreadFactory implements ThreadFactory {
        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "investiq-durable-lease-heartbeat");
            thread.setDaemon(true);
            return thread;
        }
    }

    private final JobExecutionRepository repository;
    private final Clock clock;
    private final String leaseKey;
    private final String owner;
    private final Duration duration;
    private final AtomicBoolean lost = new AtomicBoolean();
    private final Thread ownerThread;
    private final ScheduledFuture<?> heartbeat;

    private DurableJobLease(
        JobExecutionRepository repository,
        Clock clock,
        String leaseKey,
        String owner,
        Duration duration,
        Duration heartbeatInterval,
        Thread ownerThread
    ) {
        this.repository = repository;
        this.clock = clock;
        this.leaseKey = leaseKey;
        this.owner = owner;
        this.duration = duration;
        this.ownerThread = ownerThread;
        this.heartbeat = HEARTBEATS.scheduleAtFixedRate(
            this::renewInBackground,
            heartbeatInterval.toSeconds(),
            heartbeatInterval.toSeconds(),
            TimeUnit.SECONDS
        );
    }

    public static Optional<DurableJobLease> tryAcquire(
        JobExecutionRepository repository,
        Clock clock,
        String leaseKey,
        String owner,
        Duration duration,
        Duration heartbeatInterval,
        Thread ownerThread
    ) {
        if (repository == null || clock == null
            || leaseKey == null || leaseKey.isBlank()
            || owner == null || owner.isBlank()
            || duration == null || duration.isZero() || duration.isNegative()
            || heartbeatInterval == null || heartbeatInterval.isZero()
            || heartbeatInterval.isNegative()
            || heartbeatInterval.compareTo(duration) >= 0) {
            throw new IllegalArgumentException("Durable lease parameters are invalid.");
        }
        if (!repository.tryAcquire(leaseKey, owner)) {
            return Optional.empty();
        }
        try {
            return Optional.of(new DurableJobLease(
                repository,
                clock,
                leaseKey,
                owner,
                duration,
                heartbeatInterval,
                ownerThread
            ));
        } catch (RuntimeException failure) {
            repository.release(leaseKey, owner);
            throw failure;
        }
    }

    public void assertOwned() {
        if (lost.get() || !repository.renew(
            leaseKey,
            owner,
            clock.instant().plus(duration)
        )) {
            lose();
            throw new IllegalStateException("The durable lease is no longer owned.");
        }
    }

    @Override
    public void close() {
        heartbeat.cancel(false);
        repository.release(leaseKey, owner);
    }

    private void renewInBackground() {
        try {
            if (!repository.renew(
                leaseKey,
                owner,
                clock.instant().plus(duration)
            )) {
                lose();
            }
        } catch (RuntimeException failure) {
            lose();
        }
    }

    private void lose() {
        if (lost.compareAndSet(false, true) && ownerThread != null) {
            ownerThread.interrupt();
        }
    }
}
