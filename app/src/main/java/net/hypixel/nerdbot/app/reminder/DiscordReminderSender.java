package net.hypixel.nerdbot.app.reminder;

import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message.MentionType;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.hypixel.nerdbot.marmalade.discord.EmbedFactory;
import net.hypixel.nerdbot.marmalade.format.DiscordTimestamp;
import net.hypixel.nerdbot.marmalade.storage.database.model.reminder.Reminder;

import java.util.Set;
import java.util.concurrent.CompletableFuture;

@Slf4j
public class DiscordReminderSender implements ReminderSender {

    private final JDA jda;

    @Inject
    public DiscordReminderSender(JDA jda) {
        this.jda = jda;
    }

    @Override
    public void sendDue(Reminder reminder, boolean late) {
        jda.retrieveUserById(reminder.getUserId())
            .flatMap(user -> user.openPrivateChannel()
                .flatMap(channel -> channel.sendMessage(dueMessage(user.getAsMention(), reminder.getTime(), late))
                    .addEmbeds(new EmbedBuilder().setDescription(reminder.getDescription()).build())))
            .queue(
                sent -> log.info("Sent reminder '{}' to user {}", reminder.getUuid(), reminder.getUserId()),
                failure -> sendDueInChannel(reminder, failure)
            );
    }

    @Override
    public CompletableFuture<Boolean> confirmCreated(Reminder reminder) {
        return jda.retrieveUserById(reminder.getUserId())
            .flatMap(User::openPrivateChannel)
            .flatMap(channel -> channel.sendMessage("Reminder set for: " + DiscordTimestamp.toLongDateTime(reminder.getTime()))
                .addEmbeds(EmbedFactory.success(null, reminder.getDescription()).setFooter(reminder.getUuid().toString()).build())
                .setSuppressedNotifications(true))
            .submit()
            .thenApply(sent -> {
                log.debug("Sent confirmation for reminder '{}'", reminder.getUuid());
                return true;
            })
            .exceptionally(failure -> {
                logDmFailure("confirmation for", reminder, failure);
                return false;
            });
    }

    private void sendDueInChannel(Reminder reminder, Throwable failure) {
        logDmFailure("due reminder", reminder, failure);
        String channelId = reminder.getChannelId();
        if (channelId == null || channelId.isBlank()) {
            unavailableChannel(reminder);
            return;
        }

        try {
            GuildMessageChannel channel = jda.getChannelById(GuildMessageChannel.class, channelId);
            if (channel == null || !channel.canTalk()) {
                unavailableChannel(reminder);
                return;
            }

            channel.sendMessage(dueFallbackMessage(reminder.getUserId(), reminder.getTime()))
                .setAllowedMentions(Set.of(MentionType.USER))
                .mentionUsers(reminder.getUserId())
                .queue(sent -> log.info("Sent due reminder '{}' in its original channel", reminder.getUuid()),
                    error -> log.warn("Couldn't send due reminder '{}' in its original channel {}", reminder.getUuid(), channelId, error));
        } catch (RuntimeException exception) {
            log.warn("Couldn't send due reminder '{}' in its original channel {}", reminder.getUuid(), channelId, exception);
        }
    }

    private static void unavailableChannel(Reminder reminder) {
        log.warn("Couldn't send due reminder '{}' in its original channel {} because the channel is unavailable or I can't talk there",
            reminder.getUuid(), reminder.getChannelId());
    }

    private static void logDmFailure(String action, Reminder reminder, Throwable failure) {
        if (!isClosedDm(failure)) {
            log.warn("Couldn't send {} '{}' to user {}", action, reminder.getUuid(), reminder.getUserId(), failure);
        }
    }

    static boolean isClosedDm(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && !(cause instanceof ErrorResponseException)) {
            cause = cause.getCause();
        }
        return cause instanceof ErrorResponseException response
            && (response.getErrorCode() == 50007 || response.getErrorCode() == 50278);
    }

    static String dueFallbackMessage(String userId, long time) {
        return "<@" + userId + ">, a reminder set for " + DiscordTimestamp.toLongDateTime(time) + " is due but couldn't be sent by DM.";
    }

    static String dueMessage(String mention, long time, boolean late) {
        String timestamp = DiscordTimestamp.toLongDateTime(time);
        return late
            ? mention + ", while I was offline, you asked me to remind you at " + timestamp + " about: "
            : mention + ", you asked me to remind you at " + timestamp + " about: ";
    }
}
