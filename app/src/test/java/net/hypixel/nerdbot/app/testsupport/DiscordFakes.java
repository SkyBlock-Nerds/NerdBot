package net.hypixel.nerdbot.app.testsupport;

import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.SlashCommandInteraction;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.interactions.components.buttons.ButtonInteraction;
import net.dv8tion.jda.api.interactions.components.selections.StringSelectInteraction;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion;
import net.dv8tion.jda.api.interactions.modals.ModalMapping;
import net.dv8tion.jda.api.modals.Modal;
import net.dv8tion.jda.api.utils.data.DataObject;
import net.hypixel.nerdbot.discord.testsupport.CallRecorder;
import net.hypixel.nerdbot.discord.testsupport.Fakes;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Shared pieces for command tests that drive handlers through {@link CallRecorder} fakes. */
public final class DiscordFakes {

    private DiscordFakes() {
    }

    public static User user(String id) {
        return Fakes.of(User.class, Map.of("getId", id));
    }

    /** A slash command from {@code userId}, whose hook is still usable (JDA works expiry out from a timestamp the fake doesn't have). */
    public static SlashCommandInteraction slash(CallRecorder recorder, String userId) {
        return recorder.fake(SlashCommandInteraction.class, Map.of(
            "getUser", user(userId),
            "getHook", recorder.fake(InteractionHook.class, Map.of("isExpired", false))));
    }

    /** A slash command run in a channel the bot can't use. */
    public static SlashCommandInteraction slashInDetachedChannel(CallRecorder recorder, String userId) {
        return recorder.fake(SlashCommandInteraction.class, Map.of(
            "getUser", user(userId),
            "getChannel", detachedChannel(),
            "getHook", recorder.fake(InteractionHook.class, Map.of("isExpired", false))));
    }

    public static MessageChannelUnion detachedChannel() {
        return Fakes.of(MessageChannelUnion.class, Map.of("isDetached", true));
    }

    /** Checks that {@code message} was sent privately and that the interaction was not answered in any other way. */
    public static void assertOnlyReply(CallRecorder recorder, String message) {
        assertEquals(message, recorder.last("setContent").arg(0));
        assertEquals(true, recorder.last("setEphemeral").arg(0));
        assertEquals(1, recorder.calls("deferReply").size(), "reply goes through deferReply once; a second one is the command carrying on");
        assertFalse(recorder.called("editOriginal"));
        assertFalse(recorder.called("replyModal"));
    }

    public static ButtonInteraction button(CallRecorder recorder, String userId, String componentId) {
        return recorder.fake(ButtonInteraction.class, Map.of("getUser", user(userId), "getComponentId", componentId));
    }

    public static StringSelectInteraction select(CallRecorder recorder, String userId, String componentId, String value) {
        return recorder.fake(StringSelectInteraction.class, Map.of("getUser", user(userId), "getComponentId", componentId, "getValues", List.of(value)));
    }

    /** A filled-in text input, as a submitted modal reports it. */
    public static ModalMapping modalValue(String inputId, String value) {
        return new ModalMapping(null, DataObject.empty(), DataObject.empty().put("id", 0).put("custom_id", inputId).put("value", value).put("type", 4));
    }

    /** One labelled text input of a modal; a length of -1 is unlimited. */
    public record ModalField(String label, String id, TextInputStyle style, String placeholder, boolean required, int minLength, int maxLength) {
    }

    /** The text inputs of the last modal shown, in order. */
    public static List<ModalField> lastModalFields(CallRecorder recorder) {
        return ((Modal) recorder.last("replyModal").arg(0)).getComponents().stream()
            .map(component -> {
                Label label = component.asLabel();
                TextInput input = label.getChild().asTextInput();
                return new ModalField(label.getLabel(), input.getCustomId(), input.getStyle(), input.getPlaceHolder(),
                    input.isRequired(), input.getMinLength(), input.getMaxLength());
            })
            .toList();
    }

    public static String lastEditText(CallRecorder recorder) {
        return (String) recorder.last("editOriginal").arg(0);
    }

    public static List<ActionRow> lastComponents(CallRecorder recorder) {
        return lastCallItems(recorder, "setComponents", ActionRow.class);
    }

    public static List<MessageEmbed> lastEmbeds(CallRecorder recorder, String method) {
        return lastCallItems(recorder, method, MessageEmbed.class);
    }

    /**
     * The items passed to the last call of {@code method}, whether as varargs or as one collection;
     * JDA's varargs overloads hand on to the collection ones.
     */
    public static <T> List<T> lastCallItems(CallRecorder recorder, String method, Class<T> type) {
        return callItems(recorder.last(method), type);
    }

    public static <T> List<T> callItems(CallRecorder.Call call, Class<T> type) {
        List<Object> args = call.args();
        if (args.size() == 1 && args.getFirst() instanceof Collection<?> items) {
            return items.stream().map(type::cast).toList();
        }
        return args.stream().map(type::cast).toList();
    }

    public static StringSelectMenu selectMenu(ActionRow row) {
        return (StringSelectMenu) row.getActionComponents().getFirst();
    }
}
