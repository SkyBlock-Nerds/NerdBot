package net.hypixel.nerdbot.app.listener;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.ChannelFlag;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.concrete.ForumChannel;
import net.dv8tion.jda.api.entities.channel.forums.ForumTag;
import net.dv8tion.jda.api.events.channel.forum.ForumTagAddEvent;
import net.dv8tion.jda.api.events.channel.update.ChannelUpdateFlagsEvent;
import net.hypixel.nerdbot.app.channel.ChannelAccess;
import net.hypixel.nerdbot.app.config.NerdBotConfig;
import net.hypixel.nerdbot.app.metrics.PrometheusMetrics;
import net.hypixel.nerdbot.discord.testsupport.Fakes;
import net.hypixel.nerdbot.discord.testsupport.CallRecorder;
import net.hypixel.nerdbot.discord.testsupport.ManualScheduledExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static net.hypixel.nerdbot.app.testsupport.MemberFakes.MAIN_GUILD_ID;
import static net.hypixel.nerdbot.app.testsupport.BannedMessageFakes.event;
import static net.hypixel.nerdbot.app.testsupport.MemberFakes.member;
import static net.hypixel.nerdbot.app.testsupport.ThreadFakes.forumParent;
import static net.hypixel.nerdbot.app.testsupport.ThreadFakes.textChannel;
import static net.hypixel.nerdbot.app.testsupport.ThreadFakes.thread;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MetricsListenerTest {

    private final ManualScheduledExecutor scheduler = new ManualScheduledExecutor();

    private static double messages(String channelName) {
        return PrometheusMetrics.TOTAL_MESSAGES_AMOUNT.labels("none", channelName).get();
    }

    private static ForumChannel forumWithTags(String... names) {
        List<ForumTag> tags = Arrays.stream(names).map(name -> Fakes.of(ForumTag.class, Map.of("getName", name))).toList();
        return Fakes.of(ForumChannel.class, Map.of("getAvailableTags", tags));
    }

    @Test
    void threadMessagesAreCountedAgainstTheirChannel() {
        double before = messages("metrics-forum");

        MetricsListener.countMessage(member("1"), thread("20", forumParent("10", "metrics-forum")));
        MetricsListener.countMessage(member("1"), thread("21", forumParent("10", "metrics-forum")));

        assertEquals(before + 2, messages("metrics-forum"));
    }

    @Test
    void channelMessagesAreCountedAgainstTheChannel() {
        double before = messages("metrics-general");

        MetricsListener.countMessage(member("1"), textChannel("11", "metrics-general"));

        assertEquals(before + 1, messages("metrics-general"));
    }

    @Test
    void aJustBannedMembersNonNullMemberDoesNotCountAsAMessage() {
        NerdBotConfig config = new NerdBotConfig();
        config.setGuildId(MAIN_GUILD_ID);
        MetricsListener listener = new MetricsListener(new GuildScope(() -> config), Fakes.of(JDA.class, Map.of("getGuilds", List.of())), scheduler);
        double before = messages("channel-10");

        listener.onMessageSent(event(new CallRecorder(), member("1"), "10", Map.of()));

        assertEquals(before, messages("channel-10"));
    }

    @Test
    void forumTagCountsStartFromTheMainGuildsForums() {
        NerdBotConfig config = new NerdBotConfig();
        config.setGuildId(MAIN_GUILD_ID);
        Guild main = Fakes.of(Guild.class, Map.of("getId", MAIN_GUILD_ID, "getForumChannels", List.of(
            forumWithTags("metrics-tag-a", "metrics-tag-b"), forumWithTags("metrics-tag-a"))));
        Guild other = Fakes.of(Guild.class, Map.of("getId", "200", "getForumChannels", List.of(forumWithTags("metrics-tag-c"))));

        new MetricsListener(new GuildScope(() -> config), Fakes.of(JDA.class, Map.of("getGuilds", List.of(main, other))), scheduler);

        assertEquals(2, PrometheusMetrics.FORUM_TAG_AMOUNT.labels("metrics-tag-a").get());
        assertEquals(1, PrometheusMetrics.FORUM_TAG_AMOUNT.labels("metrics-tag-b").get());
        assertEquals(0, PrometheusMetrics.FORUM_TAG_AMOUNT.labels("metrics-tag-c").get());
    }

    /** The flags event for a forum whose tags arrive after the event, as they do from JDA. */
    @Nested
    class Visibility {

        private final AtomicBoolean hidden = new AtomicBoolean();
        private final AtomicReference<List<ForumTag>> tags = new AtomicReference<>(List.of());
        private final NerdBotConfig config = new NerdBotConfig();
        private final Guild[] guild = new Guild[1];
        private final ForumChannel forum = Fakes.of(ForumChannel.class, Map.of(
            "getType", ChannelType.FORUM,
            "getGuild", (CallRecorder.Answer) args -> guild[0],
            "isObfuscated", (CallRecorder.Answer) args -> hidden.get(),
            "getAvailableTags", (CallRecorder.Answer) args -> tags.get()));
        private final JDA jda = Fakes.of(JDA.class, Map.of("getGuilds", (CallRecorder.Answer) args -> List.of(guild[0])));

        @BeforeEach
        void setUp() {
            config.setGuildId(MAIN_GUILD_ID);
            guild[0] = Fakes.of(Guild.class, Map.of("getId", MAIN_GUILD_ID, "getForumChannels", List.of(forum, forumWithTags("visibility-shared"))));
        }

        @Test
        void hidingAForumTakesItsTagsOutAndZeroesTheOnesLeftNowhere() {
            tags.set(List.of(tag("visibility-shared"), tag("visibility-hidden")));
            MetricsListener listener = listener();
            assertEquals(2, forumsWith("visibility-shared"));

            hidden.set(true);
            listener.onChannelFlagsUpdate(flags(false, true));
            scheduler.advance(ChannelAccess.VISIBILITY_UPDATE_DELAY);

            assertEquals(1, forumsWith("visibility-shared"));
            assertEquals(0, forumsWith("visibility-hidden"));
        }

        @Test
        void aTagAddedSinceTheStartIsZeroedToo() {
            MetricsListener listener = listener();
            ForumTag added = tag("visibility-added");
            tags.set(List.of(added));
            listener.onForumTagAdd(new ForumTagAddEvent(jda, 0, forum, added));
            assertEquals(1, forumsWith("visibility-added"));

            hidden.set(true);
            listener.onChannelFlagsUpdate(flags(false, true));
            scheduler.advance(ChannelAccess.VISIBILITY_UPDATE_DELAY);

            assertEquals(0, forumsWith("visibility-added"));
        }

        @Test
        void showingAForumCountsTheTagsThatArriveAfterTheEvent() {
            hidden.set(true);
            tags.set(List.of(tag("visibility-old")));
            MetricsListener listener = listener();

            hidden.set(false);
            listener.onChannelFlagsUpdate(flags(true, false));
            tags.set(List.of(tag("visibility-shared"), tag("visibility-new")));
            scheduler.advance(ChannelAccess.VISIBILITY_UPDATE_DELAY);

            assertEquals(2, forumsWith("visibility-shared"));
            assertEquals(1, forumsWith("visibility-new"));
            assertEquals(0, forumsWith("visibility-old"));
        }

        @Test
        void otherFlagsDoNotRecount() {
            listener().onChannelFlagsUpdate(new ChannelUpdateFlagsEvent(jda, 0, forum, EnumSet.noneOf(ChannelFlag.class), EnumSet.of(ChannelFlag.REQUIRE_TAG)));

            assertEquals(List.of(), scheduler.pendingDelays());
        }

        private MetricsListener listener() {
            return new MetricsListener(new GuildScope(() -> config), jda, scheduler);
        }

        private ChannelUpdateFlagsEvent flags(boolean wasHidden, boolean isHidden) {
            return new ChannelUpdateFlagsEvent(jda, 0, forum, flagSet(wasHidden), flagSet(isHidden));
        }

        private EnumSet<ChannelFlag> flagSet(boolean obfuscated) {
            return obfuscated ? EnumSet.of(ChannelFlag.OBFUSCATED) : EnumSet.noneOf(ChannelFlag.class);
        }

        private double forumsWith(String tag) {
            return PrometheusMetrics.FORUM_TAG_AMOUNT.labels(tag).get();
        }

        private ForumTag tag(String name) {
            return Fakes.of(ForumTag.class, Map.of("getName", name));
        }
    }
}
