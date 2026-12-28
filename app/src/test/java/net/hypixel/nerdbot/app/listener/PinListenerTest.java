package net.hypixel.nerdbot.app.listener;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.SelfMember;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.entities.channel.unions.GuildMessageChannelUnion;
import net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.hypixel.nerdbot.discord.testsupport.Fakes;
import net.hypixel.nerdbot.app.config.NerdBotConfig;
import net.hypixel.nerdbot.app.testsupport.ChannelFakes;
import net.hypixel.nerdbot.discord.testsupport.CallRecorder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static net.hypixel.nerdbot.app.testsupport.BannedMessageFakes.event;
import static net.hypixel.nerdbot.app.testsupport.MemberFakes.MAIN_GUILD_ID;
import static net.hypixel.nerdbot.app.testsupport.MemberFakes.member;
import static net.hypixel.nerdbot.app.testsupport.ThreadFakes.forumParent;
import static net.hypixel.nerdbot.app.testsupport.ThreadFakes.textParent;
import static net.hypixel.nerdbot.app.testsupport.ThreadFakes.thread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PinListenerTest {

    private final NerdBotConfig config = new NerdBotConfig();
    private final PinListener listener = new PinListener(new GuildScope(() -> config), () -> config);
    private final CallRecorder recorder = new CallRecorder();
    private final Member poster = member("1");
    private final Set<String> parentsWithoutPinMessages = new HashSet<>();
    private boolean posterIsInTheGuild = true;
    private final SelfMember selfMember = Fakes.of(SelfMember.class, Map.of("hasPermission", (CallRecorder.Answer) args ->
        List.of((Object[]) args[1]).equals(List.of(Permission.PIN_MESSAGES)) && !parentsWithoutPinMessages.contains(((GuildChannel) args[0]).getId())));
    private final Guild guild = Fakes.of(Guild.class, Map.of(
        "getId", MAIN_GUILD_ID,
        "getSelfMember", selfMember,
        "getMemberById", (CallRecorder.Answer) args -> posterIsInTheGuild ? poster : null));

    @BeforeEach
    void setUp() {
        config.setGuildId(MAIN_GUILD_ID);
        config.getChannelConfig().setAutoPinFirstMessage(true);
    }

    @Test
    void theFirstMessageOfAForumPostIsPinned() {
        assertTrue(listener.shouldPinStarter(thread("20", forumParent("10", "forum"))));
    }

    @Test
    void threadsInTextChannelsArePinnedToo() {
        assertTrue(listener.shouldPinStarter(thread("20", textParent("10", "general"))));
    }

    @Test
    void blacklistedChannelsAreNotPinned() {
        config.getChannelConfig().setAutoPinBlacklistedChannels(new String[]{"10"});

        assertFalse(listener.shouldPinStarter(thread("20", forumParent("10", "forum"))));
    }

    @Test
    void nothingIsPinnedWhenAutoPinIsOff() {
        config.getChannelConfig().setAutoPinFirstMessage(false);

        assertFalse(listener.shouldPinStarter(thread("20", forumParent("10", "forum"))));
    }

    private Message message(boolean pinned) {
        GuildMessageChannelUnion channel = Fakes.of(GuildMessageChannelUnion.class, Map.of("getId", "10", "getGuild", guild));
        return recorder.fake(Message.class, Map.of("getId", "5", "isPinned", pinned, "getGuild", guild, "getGuildChannel", channel));
    }

    @Test
    void anUnpinnedMessageIsPinned() {
        PinListener.setPinned(message(false), true);

        assertTrue(recorder.called("pin"));
    }

    @Test
    void aPinnedMessageIsUnpinned() {
        PinListener.setPinned(message(true), false);

        assertTrue(recorder.called("unpin"));
    }

    @Test
    void aMessageAlreadyAsAskedIsLeftAlone() {
        PinListener.setPinned(message(true), true);
        PinListener.setPinned(message(false), false);

        assertFalse(recorder.called("pin"));
        assertFalse(recorder.called("unpin"));
    }

    /** The first message of a public thread, which has the thread's own id. */
    private MessageReceivedEvent starter(String threadId, String parentId) {
        ThreadChannel thread = thread(threadId, forumParent(parentId, "forum"), Map.of("getGuild", guild));
        return event(recorder, poster, threadId, Map.of("getId", threadId,
            "getChannel", ChannelFakes.changing(ThreadChannel.class, () -> thread, MessageChannelUnion.class, GuildMessageChannelUnion.class)));
    }

    @Test
    void theStarterMessageOfAThreadIsPinned() {
        listener.onMessageReceived(starter("20", "10"));

        assertEquals(1, recorder.calls("pin").size());
    }

    @Test
    void aJustBannedMembersStarterIsNotPinned() {
        posterIsInTheGuild = false;

        listener.onMessageReceived(starter("20", "10"));

        assertFalse(recorder.called("pin"));
    }

    @Test
    void aMissingPinPermissionIsLoggedOncePerParentChannel() {
        parentsWithoutPinMessages.addAll(List.of("901", "902"));
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        Logger logger = (Logger) LoggerFactory.getLogger(PinListener.class);
        logged.start();
        logger.addAppender(logged);

        try {
            listener.onMessageReceived(starter("21", "901"));
            listener.onMessageReceived(starter("22", "901"));
            listener.onMessageReceived(starter("23", "902"));
        } finally {
            logger.detachAppender(logged);
        }

        assertFalse(recorder.called("pin"));
        assertEquals(List.of(
            "Cannot pin messages in channel 901 because the bot lacks PIN_MESSAGES",
            "Cannot pin messages in channel 902 because the bot lacks PIN_MESSAGES"), logged.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
    }

    @Test
    void pinAndUnpinAreBothSkippedWithoutPinMessages() {
        parentsWithoutPinMessages.add("10");
        Message unpinned = message(false);
        Message pinned = message(true);

        PinListener.setPinned(unpinned, true);
        PinListener.setPinned(pinned, false);

        assertFalse(recorder.called("pin"));
        assertFalse(recorder.called("unpin"));
    }
}
