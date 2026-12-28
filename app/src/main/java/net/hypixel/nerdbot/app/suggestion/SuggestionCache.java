package net.hypixel.nerdbot.app.suggestion;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.ForumChannel;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.hypixel.nerdbot.app.config.NerdBotConfig;
import net.hypixel.nerdbot.app.metrics.PrometheusMetrics;
import net.hypixel.nerdbot.marmalade.collections.ArrayUtils;
import net.hypixel.nerdbot.marmalade.resilience.DiscordRequestPacer;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Every suggestion thread in the configured suggestion, alpha and project forums.
 *
 * <p>A full refresh runs hourly on the shared scheduler, and also archives and locks threads that
 * have gone quiet. Between refreshes, a vote or new post calls {@link #requestUpdate}; updates for
 * the same thread within {@link #UPDATE_DELAY} are merged into one fetch, so a burst of votes costs
 * one request and nothing blocks the thread that reported the vote.
 */
@Slf4j
@Singleton
public class SuggestionCache {

    static final Duration REFRESH_INTERVAL = Duration.ofHours(1);
    /** Keep only a small amount of one forum's work in the shared pacer, even when it has thousands of threads. */
    static final int THREADS_AHEAD = DiscordRequestPacer.DEFAULT_MAX_IN_FLIGHT;
    public static final Duration UPDATE_DELAY = Duration.ofSeconds(10);

    private record Forum(ForumChannel channel, Suggestion.ChannelType type) {
    }

    private record ThreadRefresh(Suggestion beforeRequest, Suggestion suggestion) {
    }

    private final ScheduledExecutorService scheduler;
    private final SuggestionFactory factory;
    private final Provider<NerdBotConfig> config;
    private final JDA jda;
    private final Clock clock;
    private final DiscordRequestPacer requestPacer;
    private final Map<String, Suggestion> suggestions = new ConcurrentHashMap<>();
    private final Map<String, ScheduledFuture<?>> pendingUpdates = new ConcurrentHashMap<>();
    private CompletableFuture<Void> refreshing;
    private boolean started;
    private volatile boolean initialized;

    @Inject
    public SuggestionCache(ScheduledExecutorService scheduler, SuggestionFactory factory, Provider<NerdBotConfig> config, JDA jda, Clock clock,
                           DiscordRequestPacer requestPacer) {
        this.scheduler = scheduler;
        this.factory = factory;
        this.config = config;
        this.jda = jda;
        this.clock = clock;
        this.requestPacer = requestPacer;
    }

    /** Kept for focused tests and callers that have not yet adopted the process-wide pacer. */
    public SuggestionCache(ScheduledExecutorService scheduler, SuggestionFactory factory, Provider<NerdBotConfig> config, JDA jda, Clock clock) {
        this(scheduler, factory, config, jda, clock,
            scheduler == null ? null : DiscordRequestPacer.builder().scheduler(scheduler)
                .clock(clock == null ? Clock.systemUTC() : clock).build());
    }

    /** Runs the first refresh now and then hourly; the next one is scheduled when the last finishes, so they never overlap. */
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        scheduleRefresh(Duration.ZERO);
    }

    public Optional<Suggestion> find(String threadId) {
        return Optional.ofNullable(suggestions.get(threadId));
    }

    /** Every cached suggestion, newest first. */
    public List<Suggestion> all() {
        return suggestions.values().stream()
            .sorted(Comparator.comparing(Suggestion::getTimeCreated).reversed())
            .toList();
    }

    /** False until the first complete refresh has finished, so results may be incomplete. */
    public boolean isInitialized() {
        return initialized;
    }

    /** Fetches the thread again shortly, merging repeated requests for the same thread. */
    public void requestUpdate(ThreadChannel thread) {
        try {
            pendingUpdates.computeIfAbsent(thread.getId(), threadId ->
                scheduler.schedule(() -> update(thread), UPDATE_DELAY.toMillis(), TimeUnit.MILLISECONDS));
        } catch (RejectedExecutionException shuttingDown) {
            log.debug("Not updating suggestion {} as the bot is shutting down", thread.getId());
        }
    }

    public void remove(String threadId) {
        ScheduledFuture<?> pending = pendingUpdates.remove(threadId);
        if (pending != null) {
            pending.cancel(false);
        }
        suggestions.remove(threadId);
        publishCount();
    }

    private void update(ThreadChannel thread) {
        pendingUpdates.remove(thread.getId());
        factory.build(thread, null)
            .thenAccept(suggestion -> {
                suggestions.put(thread.getId(), suggestion);
                publishCount();
            })
            .exceptionally(error -> {
                log.warn("Couldn't update suggestion '{}' (ID: {})", thread.getName(), thread.getId(), error);
                return null;
            });
    }

    private void scheduleRefresh(Duration delay) {
        try {
            scheduler.schedule(() -> {
                try {
                    refresh().whenComplete((ignored, error) -> afterRefresh(error));
                } catch (Throwable error) {
                    afterRefresh(error);
                }
            }, delay.toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException shuttingDown) {
            log.debug("Not scheduling another suggestion refresh as the bot is shutting down");
        }
    }

    private void afterRefresh(Throwable error) {
        try {
            if (error != null) {
                log.error("Suggestion cache refresh failed", error);
            }
        } finally {
            scheduleRefresh(REFRESH_INTERVAL);
        }
    }

    /**
     * Reloads every forum. A forum that fails to load keeps what was cached for it, and a thread
     * whose fetch fails keeps its last snapshot, so a Discord hiccup doesn't empty the cache.
     */
    synchronized CompletableFuture<Void> refresh() {
        if (refreshing != null) {
            return refreshing;
        }

        CompletableFuture<Void> result = new CompletableFuture<>();
        refreshing = result;
        result.whenComplete((ignored, error) -> {
            synchronized (SuggestionCache.this) {
                refreshing = null;
            }
        });

        try {
            log.info("Started suggestion cache update");
            NerdBotConfig current = config.get();
            loadForums(forums(current), current, new HashMap<>(suggestions), 0, result);
        } catch (Throwable error) {
            result.completeExceptionally(error);
        }
        return result;
    }

    private void loadForums(List<Forum> forums, NerdBotConfig current, Map<String, Suggestion> beforeRefresh, int index,
                            CompletableFuture<Void> result) {
        if (index == forums.size()) {
            try {
                initialized = true;
                publishCount();
                log.info("Finished caching {} suggestions", suggestions.size());
                result.complete(null);
            } catch (Throwable unexpected) {
                result.completeExceptionally(unexpected);
            }
            return;
        }

        try {
            Forum forum = forums.get(index);
            loadForum(forum, current, beforeRefresh).whenComplete((ignored, error) -> {
                try {
                    if (error != null) {
                        log.error("Failed to load suggestions from forum {} (ID: {})", forum.channel().getName(), forum.channel().getId(), error);
                    }
                    scheduleContinuation(Duration.ZERO, () -> loadForums(forums, current, beforeRefresh, index + 1, result), result);
                } catch (Throwable unexpected) {
                    result.completeExceptionally(unexpected);
                }
            });
        } catch (Throwable error) {
            try {
                log.error("Failed to load a suggestion forum", error);
                scheduleContinuation(Duration.ZERO, () -> loadForums(forums, current, beforeRefresh, index + 1, result), result);
            } catch (Throwable unexpected) {
                result.completeExceptionally(unexpected);
            }
        }
    }

    private CompletableFuture<Void> loadForum(Forum forum, NerdBotConfig current, Map<String, Suggestion> beforeRefresh) {
        if (forum.channel().isObfuscated() || forum.channel().isDetached()) {
            log.debug("Skipping suggestion forum {} because it is hidden from the bot", forum.channel().getId());
            return CompletableFuture.completedFuture(null);
        }
        List<ThreadChannel> active = forum.channel().getThreadChannels();
        CompletableFuture<Void> result = new CompletableFuture<>();

        // Not takeAsync(Integer.MAX_VALUE): it reserves room for that many threads up front, which always runs out of memory
        forum.channel().retrieveArchivedPublicThreadChannels().takeUntilAsync(thread -> false).whenComplete((archived, error) -> {
            try {
                if (error != null) {
                    result.completeExceptionally(error);
                    return;
                }
                Map<String, ThreadChannel> threads = new LinkedHashMap<>();
                active.stream().filter(thread -> !thread.isObfuscated() && !thread.isDetached()).forEach(thread -> threads.put(thread.getId(), thread));
                archived.stream().filter(thread -> !thread.isObfuscated() && !thread.isDetached()).forEach(thread -> threads.putIfAbsent(thread.getId(), thread));
                loadThreads(new ArrayList<>(threads.values()), forum, current, beforeRefresh, () -> {
                    try {
                        Set<String> stillThere = threads.keySet();
                        beforeRefresh.forEach((threadId, suggestion) -> {
                            if (suggestion.getParentId().equals(forum.channel().getId()) && !stillThere.contains(threadId)) {
                                suggestions.remove(threadId, suggestion);
                            }
                        });
                        publishCount();
                        result.complete(null);
                    } catch (Throwable unexpected) {
                        result.completeExceptionally(unexpected);
                    }
                }, result);
            } catch (Throwable unexpected) {
                result.completeExceptionally(unexpected);
            }
        });
        return result;
    }

    private void loadThreads(List<ThreadChannel> threads, Forum forum, NerdBotConfig current, Map<String, Suggestion> beforeRefresh,
                             Runnable finished, CompletableFuture<Void> result) {
        class ThreadQueue {

            private int next;
            private int loading;
            private boolean allThreadsFinished;

            void start() {
                List<ThreadChannel> toStart = new ArrayList<>();
                boolean shouldFinish = false;
                synchronized (this) {
                    if (allThreadsFinished) {
                        return;
                    }
                    while (loading < THREADS_AHEAD && next < threads.size()) {
                        toStart.add(threads.get(next++));
                        loading++;
                    }
                    if (loading == 0 && next == threads.size()) {
                        allThreadsFinished = true;
                        shouldFinish = true;
                    }
                }
                if (shouldFinish) {
                    finish();
                    return;
                }
                toStart.forEach(thread -> scheduleContinuation(Duration.ZERO,
                    () -> loadThread(thread, forum, current, beforeRefresh).whenComplete((ignored, error) -> completed(error)), result));
            }

            private void completed(Throwable error) {
                try {
                    if (error != null && !scheduler.isShutdown()) {
                        log.warn("Couldn't refresh a suggestion thread, keeping the last copy", error);
                    }
                    synchronized (this) {
                        loading--;
                    }
                    scheduleContinuation(Duration.ZERO, this::start, result);
                } catch (Throwable unexpected) {
                    result.completeExceptionally(unexpected);
                }
            }

            private void finish() {
                try {
                    finished.run();
                } catch (Throwable unexpected) {
                    result.completeExceptionally(unexpected);
                }
            }
        }

        new ThreadQueue().start();
    }

    private CompletableFuture<Void> loadThread(ThreadChannel thread, Forum forum, NerdBotConfig current,
                                                Map<String, Suggestion> beforeRefresh) {
        try {
            Suggestion cached = suggestions.get(thread.getId());
            if (cached != null && cached.isArchived() && thread.isArchived()
                && Objects.equals(cached.getTimeArchiveInfoLastModified(), thread.getTimeArchiveInfoLastModified())) {
                return CompletableFuture.completedFuture(null);
            }
            CompletableFuture<Void> archive = SuggestionAutoArchiver.request(thread, forum.type(), current, clock.millis())
                .map(requestPacer::submit)
                .orElseGet(() -> CompletableFuture.completedFuture(null));
            return archive.handle((ignored, error) -> {
                if (error != null && !scheduler.isShutdown()) {
                    log.warn("Failed to auto-archive/lock suggestion '{}' (ID: {})", thread.getName(), thread.getId(), error);
                }
                return null;
            }).thenCompose(ignored -> requestPacer.submit(() -> {
                Suggestion beforeRequest = suggestions.get(thread.getId());
                return factory.build(thread, forum.type()).thenApply(suggestion -> new ThreadRefresh(beforeRequest, suggestion));
            })).thenAccept(refresh -> {
                try {
                    if (refresh.beforeRequest() == null) {
                        if (!beforeRefresh.containsKey(thread.getId())) {
                            suggestions.putIfAbsent(thread.getId(), refresh.suggestion());
                        }
                    } else {
                        suggestions.replace(thread.getId(), refresh.beforeRequest(), refresh.suggestion());
                    }
                    publishCount();
                } catch (Throwable unexpected) {
                    throw new CompletionException(unexpected);
                }
            }).exceptionally(error -> {
                if (!scheduler.isShutdown()) {
                    log.warn("Couldn't refresh suggestion '{}' (ID: {}), keeping the last copy", thread.getName(), thread.getId(), error);
                }
                return null;
            });
        } catch (Throwable error) {
            log.warn("Couldn't refresh suggestion '{}' (ID: {}), keeping the last copy", thread.getName(), thread.getId(), error);
            return CompletableFuture.completedFuture(null);
        }
    }

    /** Schedules every continuation so a run of already-complete futures cannot grow the call stack. */
    private void scheduleContinuation(Duration delay, Runnable continuation, CompletableFuture<Void> result) {
        try {
            scheduler.schedule(() -> {
                try {
                    continuation.run();
                } catch (Throwable unexpected) {
                    result.completeExceptionally(unexpected);
                }
            }, delay.toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException shuttingDown) {
            // The executor is stopping. Do not mark a partial first load as initialized or log a shutdown as an error.
            result.complete(null);
        }
    }

    private List<Forum> forums(NerdBotConfig current) {
        List<Forum> forums = new ArrayList<>();
        forumById(current.getSuggestionConfig().getForumChannelId())
            .ifPresent(channel -> forums.add(new Forum(channel, Suggestion.ChannelType.NORMAL)));
        ArrayUtils.safeArrayStream(current.getAlphaProjectConfig().getAlphaForumIds())
            .map(this::forumById)
            .flatMap(Optional::stream)
            .forEach(channel -> forums.add(new Forum(channel, Suggestion.ChannelType.ALPHA)));
        ArrayUtils.safeArrayStream(current.getAlphaProjectConfig().getProjectForumIds())
            .map(this::forumById)
            .flatMap(Optional::stream)
            .forEach(channel -> forums.add(new Forum(channel, Suggestion.ChannelType.PROJECT)));
        return forums;
    }

    // An unset or malformed id in the config just means that forum isn't loaded
    private Optional<ForumChannel> forumById(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(jda.getForumChannelById(id));
        } catch (NumberFormatException malformed) {
            log.warn("Forum id '{}' in the config is not a valid id", id);
            return Optional.empty();
        }
    }

    private void publishCount() {
        PrometheusMetrics.TOTAL_SUGGESTIONS_AMOUNT.set(suggestions.size());
    }
}
