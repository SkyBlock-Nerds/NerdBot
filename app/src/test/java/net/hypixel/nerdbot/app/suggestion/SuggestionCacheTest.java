package net.hypixel.nerdbot.app.suggestion;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.ForumChannel;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.requests.restaction.pagination.ThreadChannelPaginationAction;
import net.hypixel.nerdbot.app.config.NerdBotConfig;
import net.hypixel.nerdbot.app.testsupport.FakeSuggestionFactory;
import net.hypixel.nerdbot.discord.testsupport.CallRecorder;
import net.hypixel.nerdbot.discord.testsupport.Fakes;
import net.hypixel.nerdbot.discord.testsupport.ManualScheduledExecutor;
import net.hypixel.nerdbot.marmalade.resilience.DiscordRequestPacer;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.AGREE;
import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.NOW;
import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.config;
import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.firstMessage;
import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.reaction;
import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.tag;
import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.thread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SuggestionCacheTest {

    private static final String SUGGESTIONS = "10";
    private static final String ALPHA = "11";
    private static final String PROJECT = "12";

    private final CallRecorder recorder = new CallRecorder();
    private final ManualScheduledExecutor scheduler = new ManualScheduledExecutor();
    private final Clock clock = new Clock() {
        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public java.time.Instant instant() {
            return NOW.toInstant().plus(scheduler.elapsed());
        }
    };
    private static final Duration PACER_GAP = Duration.ofMillis(1_000 / DiscordRequestPacer.DEFAULT_MAX_STARTS_PER_SECOND);
    private final NerdBotConfig config = config(SUGGESTIONS);
    private final FakeSuggestionFactory factory = new FakeSuggestionFactory(config);
    private final Map<String, ForumChannel> forums = new HashMap<>();
    private final JDA jda = Fakes.of(JDA.class, Map.of("getForumChannelById", (CallRecorder.Answer) args -> forums.get((String) args[0])));
    private final SuggestionCache cache = new SuggestionCache(scheduler, factory, () -> config, jda, clock);

    @Test
    void votesWithinTheDelayAreOneFetch() {
        ThreadChannel thread = thread(recorder, 42, SUGGESTIONS);

        cache.requestUpdate(thread);
        cache.requestUpdate(thread);
        cache.requestUpdate(thread);
        assertTrue(factory.built.isEmpty(), "nothing is fetched on the caller's thread");

        scheduler.advance(SuggestionCache.UPDATE_DELAY);

        assertEquals(List.of("42"), factory.built);
        assertTrue(cache.find("42").isPresent());
    }

    @Test
    void aVoteAfterTheUpdateFetchesAgain() {
        ThreadChannel thread = thread(recorder, 42, SUGGESTIONS);
        cache.requestUpdate(thread);
        scheduler.advance(SuggestionCache.UPDATE_DELAY);

        cache.requestUpdate(thread);
        scheduler.advance(SuggestionCache.UPDATE_DELAY);

        assertEquals(List.of("42", "42"), factory.built);
    }

    @Test
    void anUpdateUsesTheLatestVotes() {
        ThreadChannel thread = thread(recorder, 42, SUGGESTIONS);
        factory.firstMessage("42", firstMessage(42, 500, NOW, reaction(AGREE, 3)));

        cache.requestUpdate(thread);
        scheduler.advance(SuggestionCache.UPDATE_DELAY);

        assertEquals(3, cache.find("42").orElseThrow().getAgrees());
    }

    @Test
    void aFailedUpdateKeepsTheLastCopy() {
        ThreadChannel thread = thread(recorder, 42, SUGGESTIONS);
        factory.firstMessage("42", firstMessage(42, 500, NOW, reaction(AGREE, 3)));
        cache.requestUpdate(thread);
        scheduler.advance(SuggestionCache.UPDATE_DELAY);

        factory.failFor("42");
        cache.requestUpdate(thread);
        scheduler.advance(SuggestionCache.UPDATE_DELAY);

        assertEquals(3, cache.find("42").orElseThrow().getAgrees());
    }

    @Test
    void removingCancelsAPendingUpdate() {
        ThreadChannel thread = thread(recorder, 42, SUGGESTIONS);
        cache.requestUpdate(thread);

        cache.remove("42");
        scheduler.advance(SuggestionCache.UPDATE_DELAY);

        assertTrue(factory.built.isEmpty());
        assertTrue(cache.find("42").isEmpty());
    }

    @Test
    void refreshLoadsActiveAndArchivedThreadsOnce() {
        ThreadChannel active = thread(recorder, 1, SUGGESTIONS);
        ThreadChannel archived = thread(recorder, 2, SUGGESTIONS);
        forum(SUGGESTIONS, List.of(active), CompletableFuture.completedFuture(List.of(archived, active)));

        refresh();

        assertEquals(List.of("1", "2"), factory.built);
        assertEquals(2, cache.all().size());
        assertTrue(cache.isInitialized());
    }

    @Test
    void threadsThatAreGoneAreDroppedButOnlyFromTheirOwnForum() {
        config.getAlphaProjectConfig().setAlphaForumIds(new String[]{ALPHA});
        forum(SUGGESTIONS, List.of(thread(recorder, 1, SUGGESTIONS), thread(recorder, 2, SUGGESTIONS)), CompletableFuture.completedFuture(List.of()));
        forum(ALPHA, List.of(thread(recorder, 3, ALPHA)), CompletableFuture.completedFuture(List.of()));
        refresh();

        forum(SUGGESTIONS, List.of(thread(recorder, 1, SUGGESTIONS)), CompletableFuture.completedFuture(List.of()));
        refresh();

        assertTrue(cache.find("1").isPresent());
        assertTrue(cache.find("2").isEmpty());
        assertTrue(cache.find("3").isPresent());
    }

    @Test
    void aForumThatFailsToLoadKeepsWhatWasCached() {
        forum(SUGGESTIONS, List.of(thread(recorder, 1, SUGGESTIONS)), CompletableFuture.completedFuture(List.of()));
        refresh();

        forum(SUGGESTIONS, List.of(), CompletableFuture.failedFuture(new IllegalStateException("Discord is down")));
        refresh();

        assertTrue(cache.find("1").isPresent());
    }

    @Test
    void aForumHiddenFromTheBotIsNotReadAndKeepsWhatWasCached() {
        for (String how : List.of("isObfuscated", "isDetached")) {
            forum(SUGGESTIONS, List.of(thread(recorder, 1, SUGGESTIONS)), CompletableFuture.completedFuture(List.of()));
            refresh();
            AtomicInteger lookups = new AtomicInteger();
            unreadableForum(SUGGESTIONS, how, lookups);

            refresh();

            assertTrue(cache.find("1").isPresent(), how);
            assertEquals(0, lookups.get(), how);
        }
    }

    // JDA checks access before it makes the request, so a forum hidden since the last update throws rather than failing the future
    @Test
    void aLookupThatThrowsKeepsWhatWasCachedAndTheHourlyRefreshRunning() {
        config.getAlphaProjectConfig().setAlphaForumIds(new String[]{ALPHA});
        forum(SUGGESTIONS, List.of(thread(recorder, 1, SUGGESTIONS)), CompletableFuture.completedFuture(List.of()));
        cache.start();
        scheduler.advance(Duration.ZERO);
        scheduler.advance(PACER_GAP);

        AtomicInteger lookups = new AtomicInteger();
        unreadableForum(SUGGESTIONS, "isNSFW", lookups);
        forum(ALPHA, List.of(thread(recorder, 3, ALPHA)), CompletableFuture.completedFuture(List.of()));
        scheduler.advance(SuggestionCache.REFRESH_INTERVAL);
        scheduler.advance(PACER_GAP);

        assertEquals(1, lookups.get());
        assertTrue(cache.find("1").isPresent());
        assertTrue(cache.find("3").isPresent(), "the other forums still load");
        assertEquals(List.of(SuggestionCache.REFRESH_INTERVAL.minus(PACER_GAP.multipliedBy(2))), scheduler.pendingDelays());
    }

    @Test
    void aThreadThatFailsToBuildKeepsItsLastCopy() {
        ThreadChannel thread = thread(recorder, 1, SUGGESTIONS);
        forum(SUGGESTIONS, List.of(thread), CompletableFuture.completedFuture(List.of()));
        refresh();

        factory.failFor("1");
        refresh();

        assertTrue(cache.find("1").isPresent());
    }

    @Test
    void refreshArchivesQuietThreads() {
        config.getSuggestionConfig().setAutoArchiveThreshold(24);
        ThreadChannel quiet = thread(recorder, 1, SUGGESTIONS, NOW.minusDays(3), false, false, List.of());
        forum(SUGGESTIONS, List.of(quiet), CompletableFuture.completedFuture(List.of()));

        refresh();

        assertEquals(true, recorder.last("setArchived").arg(0));
    }

    @Test
    void anUnsetOrMalformedForumIdIsSkipped() {
        config.getSuggestionConfig().setForumChannelId("");
        config.getAlphaProjectConfig().setAlphaForumIds(new String[]{"not-an-id"});
        JDA strictJda = Fakes.of(JDA.class, Map.of("getForumChannelById", (CallRecorder.Answer) args -> {
            throw new NumberFormatException("not a snowflake");
        }));
        SuggestionCache strict = new SuggestionCache(scheduler, factory, () -> config, strictJda, Clock.systemUTC());

        finish(strict.refresh());

        assertTrue(strict.isInitialized());
        assertTrue(strict.all().isEmpty());
    }

    @Test
    void startRefreshesNowAndThenEveryHourWithoutOverlap() {
        forum(SUGGESTIONS, List.of(thread(recorder, 1, SUGGESTIONS)), CompletableFuture.completedFuture(List.of()));

        cache.start();
        scheduler.advance(Duration.ZERO);
        scheduler.advance(Duration.ZERO);
        assertEquals(1, factory.built.size());
        scheduler.advance(PACER_GAP);
        assertEquals(List.of(SuggestionCache.REFRESH_INTERVAL.minus(PACER_GAP)), scheduler.pendingDelays());

        scheduler.advance(SuggestionCache.REFRESH_INTERVAL);
        assertEquals(2, factory.built.size());
        scheduler.advance(PACER_GAP);
        assertEquals(1, scheduler.pendingDelays().size());
    }

    @Test
    void allIsNewestFirst() {
        forum(SUGGESTIONS, List.of(
            thread(recorder, 1, SUGGESTIONS, NOW.minusDays(2), false, false, List.of()),
            thread(recorder, 2, SUGGESTIONS, NOW, false, false, List.of())), CompletableFuture.completedFuture(List.of()));

        refresh();

        assertEquals(List.of("2", "1"), cache.all().stream().map(Suggestion::getThreadId).toList());
    }

    @Test
    void shuttingDownStopsNewWorkQuietly() {
        scheduler.shutdownNow();

        cache.requestUpdate(thread(recorder, 1, SUGGESTIONS));
        cache.start();

        assertFalse(cache.isInitialized());
    }

    @Test
    void refreshesThousandsOfThreadsThroughTheSharedPacer() {
        config.getAlphaProjectConfig().setAlphaForumIds(new String[]{ALPHA});
        config.getAlphaProjectConfig().setProjectForumIds(new String[]{PROJECT});
        ControlledSuggestionFactory controlled = new ControlledSuggestionFactory(config, scheduler);
        SuggestionCache limited = new SuggestionCache(scheduler, controlled, () -> config, jda, clock);
        forum(SUGGESTIONS, threads(1, 1_000, SUGGESTIONS), CompletableFuture.completedFuture(List.of()));
        forum(ALPHA, threads(1_001, 1_000, ALPHA), CompletableFuture.completedFuture(List.of()));
        forum(PROJECT, threads(2_001, 1_000, PROJECT), CompletableFuture.completedFuture(List.of()));

        CompletableFuture<Void> refresh = limited.refresh();
        scheduler.advance(Duration.ZERO);
        for (int index = 0; index < 3_000; index++) {
            assertEquals(index + 1, controlled.started);
            assertEquals(1, controlled.maximumInFlight);
            assertEquals(PACER_GAP.multipliedBy(index), controlled.startedAt.get(index));
            controlled.completeNext();
            scheduler.advance(PACER_GAP);
        }

        assertTrue(refresh.isDone());
        assertTrue(limited.isInitialized());
    }

    @Test
    void stopsAskingWhenDiscordStopsAnsweringThousandsOfThreads() {
        config.getAlphaProjectConfig().setAlphaForumIds(new String[]{ALPHA});
        ControlledSuggestionFactory controlled = new ControlledSuggestionFactory(config, scheduler);
        SuggestionCache limited = new SuggestionCache(scheduler, controlled, () -> config, jda, clock);
        forum(SUGGESTIONS, threads(1, 2_000, SUGGESTIONS), CompletableFuture.completedFuture(List.of()));
        forum(ALPHA, threads(2_001, 2_000, ALPHA), CompletableFuture.completedFuture(List.of()));

        limited.refresh();
        scheduler.advance(Duration.ofMinutes(10));

        assertEquals(5, controlled.started, "requests waiting on a rate limit must hold back the rest");
        controlled.completeNext();
        scheduler.advance(Duration.ofMinutes(1));
        assertEquals(6, controlled.started);
        assertEquals(5, controlled.maximumInFlight);
    }

    @Test
    void archivedThreadsAreSkippedOnlyAfterTheyWereCachedAsArchived() {
        ThreadChannel archived = thread(recorder, 1, SUGGESTIONS, NOW, true, false, List.of());
        forum(SUGGESTIONS, List.of(), CompletableFuture.completedFuture(List.of(archived)));
        refresh();
        assertEquals(List.of("1"), factory.built);

        refresh();
        assertEquals(List.of("1"), factory.built, "an unchanged archived thread cannot receive reactions");

        forum(SUGGESTIONS, List.of(thread(recorder, 1, SUGGESTIONS)), CompletableFuture.completedFuture(List.of()));
        refresh();
        assertEquals(List.of("1", "1"), factory.built, "a reopened thread must be refreshed");
    }

    @Test
    void archivedThreadsAreRefreshedWhenTheyWereUnarchivedAndRearchived() {
        ThreadChannel firstArchive = thread(recorder, 1, SUGGESTIONS, NOW, true, false, List.of(), true, NOW);
        forum(SUGGESTIONS, List.of(), CompletableFuture.completedFuture(List.of(firstArchive)));
        refresh();
        assertFalse(cache.find("1").orElseThrow().isGreenlit());

        ThreadChannel rearchived = thread(recorder, 1, SUGGESTIONS, NOW, true, false, List.of(tag("Greenlit")), true, NOW.plusMinutes(1));
        forum(SUGGESTIONS, List.of(), CompletableFuture.completedFuture(List.of(rearchived)));
        refresh();

        assertEquals(List.of("1", "1"), factory.built);
        assertTrue(cache.find("1").orElseThrow().isGreenlit());
    }

    @Test
    void aSecondRefreshWaitsForTheFirstAndShutdownLeavesTheFirstLoadUninitialized() {
        ControlledSuggestionFactory controlled = new ControlledSuggestionFactory(config, scheduler);
        SuggestionCache limited = new SuggestionCache(scheduler, controlled, () -> config, jda, clock);
        forum(SUGGESTIONS, List.of(thread(recorder, 1, SUGGESTIONS), thread(recorder, 2, SUGGESTIONS)), CompletableFuture.completedFuture(List.of()));

        CompletableFuture<Void> first = limited.refresh();
        scheduler.advance(Duration.ZERO);
        assertEquals(first, limited.refresh());
        assertEquals(1, controlled.started);
        scheduler.shutdownNow();
        controlled.completeNext();

        assertTrue(first.isDone());
        assertFalse(limited.isInitialized());
        assertEquals(1, controlled.started, "shutdown must not start another request");
    }

    @Test
    void anEventUpdateDuringARefreshIsNotOverwrittenByTheOlderRefreshRequest() {
        ControlledSuggestionFactory controlled = new ControlledSuggestionFactory(config, scheduler);
        SuggestionCache limited = new SuggestionCache(scheduler, controlled, () -> config, jda, clock);
        ThreadChannel thread = thread(recorder, 1, SUGGESTIONS);
        forum(SUGGESTIONS, List.of(thread), CompletableFuture.completedFuture(List.of()));

        CompletableFuture<Void> refresh = limited.refresh();
        limited.requestUpdate(thread);
        scheduler.advance(SuggestionCache.UPDATE_DELAY);
        controlled.completeLast();
        Suggestion fromEvent = limited.find("1").orElseThrow();
        controlled.completeNext();
        scheduler.advance(PACER_GAP);

        assertTrue(refresh.isDone());
        assertEquals(fromEvent, limited.find("1").orElseThrow());
    }

    @Test
    void anEventBeforeAThreadRefreshRequestIsReplacedByThatNewerRefresh() {
        ControlledSuggestionFactory controlled = new ControlledSuggestionFactory(config, scheduler);
        SuggestionCache limited = new SuggestionCache(scheduler, controlled, () -> config, jda, clock,
            DiscordRequestPacer.builder().scheduler(scheduler).clock(clock).maxInFlight(1).build());
        ThreadChannel first = thread(recorder, 1, SUGGESTIONS);
        ThreadChannel target = thread(recorder, 2, SUGGESTIONS);
        forum(SUGGESTIONS, List.of(first, target), CompletableFuture.completedFuture(List.of()));

        limited.requestUpdate(target);
        scheduler.advance(SuggestionCache.UPDATE_DELAY);
        controlled.completeNext();

        CompletableFuture<Void> refresh = limited.refresh();
        scheduler.advance(Duration.ZERO);
        limited.requestUpdate(target);
        scheduler.advance(SuggestionCache.UPDATE_DELAY);
        controlled.completeLast();
        Suggestion fromEvent = limited.find("2").orElseThrow();
        controlled.completeNext();
        scheduler.advance(PACER_GAP);
        controlled.completeNext();
        scheduler.advance(PACER_GAP);

        assertTrue(refresh.isDone());
        assertTrue(fromEvent != limited.find("2").orElseThrow());
    }

    @Test
    void anUnexpectedForumCallbackErrorDoesNotStallTheRefreshChain() {
        config.getAlphaProjectConfig().setAlphaForumIds(new String[]{ALPHA});
        ThreadChannel broken = Fakes.of(ThreadChannel.class, Map.of("isObfuscated", (CallRecorder.Answer) args -> {
            throw new IllegalStateException("bad cached thread");
        }));
        forum(SUGGESTIONS, List.of(), CompletableFuture.completedFuture(List.of(broken)));
        forum(ALPHA, List.of(thread(recorder, 2, ALPHA)), CompletableFuture.completedFuture(List.of()));

        cache.start();
        scheduler.advance(PACER_GAP);

        assertTrue(cache.find("2").isPresent());
        assertEquals(List.of(SuggestionCache.REFRESH_INTERVAL.minus(PACER_GAP)), scheduler.pendingDelays());
    }

    private List<ThreadChannel> threads(long first, int count, String forumId) {
        return IntStream.range(0, count).mapToObj(offset -> thread(recorder, first + offset, forumId)).toList();
    }

    private void refresh() {
        finish(cache.refresh());
    }

    private void finish(CompletableFuture<Void> refresh) {
        while (!refresh.isDone()) {
            scheduler.advance(PACER_GAP);
        }
        refresh.join();
    }

    private void unreadableForum(String id, String flag, AtomicInteger lookups) {
        forums.put(id, Fakes.of(ForumChannel.class, Map.of("getId", id, "getName", "___hidden___", flag, true,
            "retrieveArchivedPublicThreadChannels", (CallRecorder.Answer) args -> {
                lookups.incrementAndGet();
                throw new IllegalStateException("Missing access");
            })));
    }

    private void forum(String id, List<ThreadChannel> active, CompletableFuture<List<ThreadChannel>> archived) {
        ThreadChannelPaginationAction archivedAction = recorder.fake(ThreadChannelPaginationAction.class, Map.of("takeUntilAsync", archived));
        forums.put(id, Fakes.of(ForumChannel.class, Map.of(
            "getId", id,
            "getName", "forum " + id,
            "getThreadChannels", active,
            "retrieveArchivedPublicThreadChannels", archivedAction)));
    }

    private static final class ControlledSuggestionFactory extends FakeSuggestionFactory {

        private record Request(ThreadChannel thread, Suggestion.ChannelType type, CompletableFuture<Suggestion> future) {
        }

        private final ManualScheduledExecutor scheduler;
        private final List<Request> pending = new java.util.ArrayList<>();
        private final List<Duration> startedAt = new java.util.ArrayList<>();
        private int started;
        private int inFlight;
        private int maximumInFlight;

        private ControlledSuggestionFactory(NerdBotConfig config, ManualScheduledExecutor scheduler) {
            super(config);
            this.scheduler = scheduler;
        }

        @Override
        public CompletableFuture<Suggestion> build(ThreadChannel thread, Suggestion.ChannelType knownType) {
            started++;
            startedAt.add(scheduler.elapsed());
            maximumInFlight = Math.max(maximumInFlight, ++inFlight);
            CompletableFuture<Suggestion> result = new CompletableFuture<>();
            pending.add(new Request(thread, knownType, result));
            return result;
        }

        private void completeNext() {
            Request request = pending.removeFirst();
            complete(request);
        }

        private void completeLast() {
            Request request = pending.removeLast();
            complete(request);
        }

        private void complete(Request request) {
            super.build(request.thread(), request.type()).whenComplete((suggestion, error) -> {
                inFlight--;
                if (error == null) {
                    request.future().complete(suggestion);
                } else {
                    request.future().completeExceptionally(error);
                }
            });
        }
    }
}
