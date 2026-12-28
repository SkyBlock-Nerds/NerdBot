package net.hypixel.nerdbot.app.reminder;

import net.hypixel.nerdbot.marmalade.storage.database.model.reminder.Reminder;

import java.util.concurrent.CompletableFuture;

/** Direct messages about reminders. Failures are logged, never thrown. */
public interface ReminderSender {

    /**
     * @param late whether the reminder came due while the bot was offline
     */
    void sendDue(Reminder reminder, boolean late);

    /** @return whether the confirmation DM was sent */
    CompletableFuture<Boolean> confirmCreated(Reminder reminder);
}
