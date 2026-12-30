package io.github.prjudge.github;

import io.github.prjudge.github.GitHubEvents.Job;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static io.github.prjudge.Json.MAPPER;

/** Single-host, at-least-once delivery. Keep work pending until its outcome is saved. */
final class DeliveryQueue implements AutoCloseable {
    private static final int CAPACITY = 64;
    private static final int RECENT = 2048;
    private static final int WORKERS = 4;
    private static final int MAX_BYTES = 1024 * 1024;
    private static final int MAX_ATTEMPTS = 3;

    @FunctionalInterface
    interface Handler {
        void process(Job job) throws Exception;
    }

    private record Pending(Job job, int failures) {
        Pending {
            if (job == null || failures < 0 || failures >= MAX_ATTEMPTS) throw new IllegalArgumentException("Invalid job");
        }
    }
    private record State(List<Pending> pending, List<String> completed) {
        State {
            pending = List.copyOf(pending);
            completed = List.copyOf(completed);
            if (pending.size() > CAPACITY || completed.size() > RECENT) throw new IllegalArgumentException("Invalid queue");
        }
    }

    private final Path file;
    private final Handler handler;
    private final FileChannel owner;
    private final ScheduledThreadPoolExecutor workers = new ScheduledThreadPoolExecutor(WORKERS);
    private final Set<Long> running = new HashSet<>();
    private State state;
    private boolean started;
    private boolean stopped;

    DeliveryQueue(Path directory, Handler handler) throws IOException {
        this.handler = handler;
        ReviewStore.requirePrivateDirectory(directory);
        file = directory.resolve("webhooks.json");
        owner = FileChannel.open(directory.resolve("webhooks.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            if (owner.tryLock() == null) throw new IOException("Webhook queue already active");
            state = ReviewStore.read(file, State.class, MAX_BYTES);
            if (state == null) state = new State(List.of(), List.of());
        } catch (OverlappingFileLockException busy) {
            owner.close();
            throw new IOException("Webhook queue already active", busy);
        } catch (IOException | RuntimeException error) {
            owner.close();
            throw error;
        }
        workers.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    synchronized void start() {
        started = true;
        dispatch();
    }

    synchronized int enqueue(Job job) throws IOException {
        if (stopped) return 503;
        if (state.completed().contains(job.delivery()) ||
                state.pending().stream().anyMatch(item -> item.job().delivery().equals(job.delivery()))) return 204;
        if (state.pending().size() >= CAPACITY) return 503;
        var pending = new ArrayList<>(state.pending());
        pending.add(new Pending(job, 0));
        persist(new State(pending, state.completed()));
        dispatch();
        return 202;
    }

    private void persist(State next) throws IOException {
        byte[] bytes = MAPPER.writeValueAsBytes(next);
        if (bytes.length > MAX_BYTES) throw new IOException("Queue too large");
        ReviewStore.write(file, bytes);
        state = next;
    }

    // Called with this monitor held. Never wait for GitHub or the reviewer under the lock.
    private void dispatch() {
        if (!started || stopped) return;
        for (var item : state.pending()) {
            if (running.size() == WORKERS) return;
            if (running.add(item.job().repository())) {
                long seconds = (long) item.failures() * item.failures();
                workers.schedule(() -> execute(item), seconds, TimeUnit.SECONDS);
            }
        }
    }

    private enum Outcome { COMPLETED, RETRY, REDELIVER }

    private void execute(Pending item) {
        Outcome outcome = Outcome.RETRY;
        try {
            handler.process(item.job());
            outcome = Outcome.COMPLETED;
        } catch (GitHubCheck.Unconfirmed absent) {
            // The publication path has exhausted its retries. Replaying a whole push could
            // rerun the model for every PR on that branch. Keep this ID eligible for redelivery.
            System.err.println("Delivery " + item.job().delivery() + " deferred. " + absent.getMessage());
            outcome = Outcome.REDELIVER;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (workers.isShutdown()) return;
        } catch (Exception failure) {
            System.err.println("Delivery " + item.job().delivery() + " failed (" + failure.getClass().getSimpleName() + ").");
        }
        finish(item, outcome);
    }

    private synchronized void finish(Pending item, Outcome outcome) {
        var pending = new ArrayList<>(state.pending());
        var completed = new ArrayList<>(state.completed());
        int index = pending.indexOf(item);
        if (outcome == Outcome.RETRY && item.failures() + 1 < MAX_ATTEMPTS) {
            pending.set(index, new Pending(item.job(), item.failures() + 1));
        } else {
            pending.remove(index);
            if (outcome == Outcome.COMPLETED) {
                completed.add(item.job().delivery());
                if (completed.size() > RECENT) completed.removeFirst();
            } else {
                System.err.println("Redeliver " + item.job().delivery() + " after fixing the failure.");
            }
        }
        try {
            persist(new State(pending, completed));
        } catch (IOException | RuntimeException error) {
            stopped = true;
            System.err.println("Queue storage unavailable. Repair and restart to resume pending deliveries.");
            return;
        }
        running.remove(item.job().repository());
        dispatch();
    }

    @Override
    public void close() {
        synchronized (this) {
            stopped = true;
            workers.shutdown();
        }
        try {
            if (!workers.awaitTermination(5, TimeUnit.SECONDS)) workers.shutdownNow();
            if (workers.awaitTermination(5, TimeUnit.SECONDS)) owner.close();
        } catch (InterruptedException interrupted) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        } catch (IOException failure) {
            System.err.println("Could not close the webhook lock.");
        }
    }
}
