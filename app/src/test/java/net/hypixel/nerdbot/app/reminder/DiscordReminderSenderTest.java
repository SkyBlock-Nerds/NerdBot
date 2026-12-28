package net.hypixel.nerdbot.app.reminder;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message.MentionType;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.requests.ErrorResponse;
import net.dv8tion.jda.api.requests.Response;
import net.dv8tion.jda.api.requests.restaction.CacheRestAction;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import net.hypixel.nerdbot.discord.testsupport.CallRecorder;
import net.hypixel.nerdbot.discord.testsupport.Fakes;
import net.hypixel.nerdbot.marmalade.storage.database.model.reminder.Reminder;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.ResponseBody;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.HashMap;
import java.util.Collection;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscordReminderSenderTest {

    private static final long TIME = 1_800_000_000_000L;

    @Test
    void onTimeMessage() {
        assertEquals("<@1>, you asked me to remind you at <t:1800000000:F> about: ",
            DiscordReminderSender.dueMessage("<@1>", TIME, false));
    }

    @Test
    void lateMessageSaysTheBotWasOffline() {
        assertEquals("<@1>, while I was offline, you asked me to remind you at <t:1800000000:F> about: ",
            DiscordReminderSender.dueMessage("<@1>", TIME, true));
    }

    @Test
    void failedDueDmPostsAPrivateFallbackInTheOriginalChannel() {
        CallRecorder recorder = new CallRecorder();
        GuildMessageChannel channel = channel(recorder, true);
        DiscordReminderSender sender = new DiscordReminderSender(jda(recorder, channel));
        Reminder reminder = new Reminder("private reminder", TIME, "2", "1");

        sender.sendDue(reminder, false);

        assertEquals("<@1>, a reminder set for <t:1800000000:F> is due but couldn't be sent by DM.", recorder.last("sendMessage").arg(0));
        assertFalse(((String) recorder.last("sendMessage").arg(0)).contains(reminder.getDescription()));
        assertEquals(Set.of(MentionType.USER), recorder.last("setAllowedMentions").arg(0));
        assertEquals(Set.of("1"), Set.copyOf((Collection<String>) recorder.last("mentionUsers").arg(0)));
    }

    @Test
    void missingOrUnspeakableOriginalChannelsDoNotThrowOrPost() {
        CallRecorder missingRecorder = new CallRecorder();
        DiscordReminderSender missing = new DiscordReminderSender(jda(missingRecorder, null));
        assertDoesNotThrow(() -> missing.sendDue(new Reminder("private", TIME, null, "1"), false));
        assertDoesNotThrow(() -> missing.sendDue(new Reminder("private", TIME, " ", "1"), false));
        assertDoesNotThrow(() -> missing.sendDue(new Reminder("private", TIME, "2", "1"), false));
        assertFalse(missingRecorder.called("sendMessage"));

        CallRecorder unspeakableRecorder = new CallRecorder();
        DiscordReminderSender unspeakable = new DiscordReminderSender(jda(unspeakableRecorder, channel(unspeakableRecorder, false)));
        assertDoesNotThrow(() -> unspeakable.sendDue(new Reminder("private", TIME, "2", "1"), false));
        assertFalse(unspeakableRecorder.called("sendMessage"));
    }

    @Test
    void closedDmErrorsAreRecognizedWithoutTreatingOtherErrorsAsExpected() {
        assertTrue(DiscordReminderSender.isClosedDm(discordError(50007)));
        assertTrue(DiscordReminderSender.isClosedDm(discordError(50278)));
        assertFalse(DiscordReminderSender.isClosedDm(discordError(50001)));
    }

    private static JDA jda(CallRecorder recorder, GuildMessageChannel channel) {
        CacheRestAction<User> failedDm = recorder.fake(CacheRestAction.class, Map.of("queue", (CallRecorder.Answer) args -> {
            ((Consumer<Throwable>) args[1]).accept(discordError(50007));
            return null;
        }));
        Map<String, Object> answers = new HashMap<>();
        answers.put("retrieveUserById", failedDm);
        answers.put("getChannelById", channel);
        return recorder.fake(JDA.class, answers);
    }

    private static GuildMessageChannel channel(CallRecorder recorder, boolean canTalk) {
        MessageCreateAction message = recorder.fake(MessageCreateAction.class);
        return recorder.fake(GuildMessageChannel.class, Map.of("canTalk", canTalk, "sendMessage", message));
    }

    private static ErrorResponseException discordError(int code) {
        okhttp3.Response response = new okhttp3.Response.Builder()
            .request(new Request.Builder().url("https://example.test").build())
            .protocol(Protocol.HTTP_1_1)
            .code(400)
            .message("Bad Request")
            .body(ResponseBody.create("{\"code\":" + code + ",\"message\":\"error\"}", MediaType.get("application/json")))
            .build();
        return ErrorResponseException.create(ErrorResponse.CANNOT_SEND_TO_USER, new Response(response, 0, Set.of()));
    }
}
