package net.hypixel.nerdbot.app.command;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import net.dv8tion.jda.api.components.Component;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.buttons.ButtonStyle;
import net.dv8tion.jda.api.components.container.Container;
import net.dv8tion.jda.api.components.container.ContainerChildComponent;
import net.dv8tion.jda.api.components.section.Section;
import net.dv8tion.jda.api.components.separator.Separator;
import net.dv8tion.jda.api.components.textdisplay.TextDisplay;
import net.dv8tion.jda.api.components.thumbnail.Thumbnail;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.forums.ForumTag;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.dv8tion.jda.api.utils.messages.MessageEditBuilder;
import net.dv8tion.jda.api.utils.messages.MessageEditData;
import net.hypixel.nerdbot.app.suggestion.Suggestion;
import net.hypixel.nerdbot.discord.config.EmojiConfig;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** The message staff greenlight, deny or lock a suggestion from. */
@UtilityClass
class ReviewCard {

    /** Finds the status line again when the card is updated after a decision. */
    static final int STATUS_ID = 1_001;
    static final int PENDING_COLOR = 0xFAA61A;
    /** Room kept for the decision, which is longer than the waiting text and is added to a card that may already be full. */
    static final int STATUS_RESERVE = 200;
    static final String SHORTENED = "-# Shortened to fit. Open the suggestion to read the rest.";
    static final String NO_TEXT = "-# This post has no text. Open the suggestion to see it.";

    private static final int TITLE_LIMIT = 250;
    private static final int BAR_LENGTH = 10;
    /** How far back a shortened body may be cut to end on a whole word. */
    private static final int WORD_SEARCH = 100;
    private static final String CODE_FENCE = "```";
    private static final String GAP = "\u2003";

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    enum Outcome {
        GREENLIT("Greenlit", ButtonStyle.SUCCESS, 0x57F287),
        DENIED("Denied", ButtonStyle.DANGER, 0xED4245),
        LOCKED("Locked", ButtonStyle.SECONDARY, 0x80848E);

        final String label;
        final ButtonStyle style;
        final int color;

        private String emoji(EmojiConfig emojis) {
            return switch (this) {
                case GREENLIT -> emojiText("greenlit", emojis.getGreenlitEmojiId(), "\u2705");
                case DENIED -> emojiText("disagree", emojis.getDisagreeEmojiId(), "\u274C");
                case LOCKED -> "\uD83D\uDD12";
            };
        }

        /** Replaces the review buttons, so nobody can decide twice. */
        Button button() {
            return Button.of(style, SuggestionCommands.REVIEW_PREFIX + "-completed", label).asDisabled();
        }
    }

    static MessageCreateData pending(Suggestion suggestion, Message firstMessage, List<ForumTag> tags, EmojiConfig emojis) {
        User author = firstMessage.getAuthor();
        String heading = "-# \uD83D\uDCCB GREENLIT REVIEW REQUEST\n## "
            + MarkdownSanitizer.escape(shorten(suggestion.getThreadName(), TITLE_LIMIT));
        String byline = "Suggested by " + (author == null ? "an unknown user" : "<@" + author.getId() + ">")
            + " \u2022 " + relativeTime(firstMessage.getTimeCreated().toInstant());
        String votes = votes(suggestion, emojis);
        String tagLine = tagLine(tags);
        String footer = "-# Suggestion ID: " + suggestion.getThreadId() + (author == null ? "" : " \u2022 User ID: " + author.getId());

        int bodyLimit = Message.MAX_CONTENT_LENGTH_COMPONENT_V2 - STATUS_RESERVE - SHORTENED.length()
            - heading.length() - byline.length() - votes.length() - tagLine.length() - footer.length();
        String content = firstMessage.getContentRaw().strip();
        String body = shortenBody(content, bodyLimit);

        List<ContainerChildComponent> components = new ArrayList<>();
        components.addAll(header(author, TextDisplay.of(heading), TextDisplay.of(byline)));
        components.add(TextDisplay.of("\uD83D\uDD50 **Waiting for review**").withUniqueId(STATUS_ID));
        components.add(Separator.createDivider(Separator.Spacing.LARGE));
        components.add(TextDisplay.of(body.isEmpty() ? NO_TEXT : body));
        if (!body.equals(content)) {
            components.add(TextDisplay.of(SHORTENED));
        }
        components.add(Separator.createDivider(Separator.Spacing.LARGE));
        components.add(TextDisplay.of(votes));
        components.add(TextDisplay.of(tagLine));
        components.add(Separator.createDivider(Separator.Spacing.SMALL));
        components.add(TextDisplay.of(footer));

        List<Button> buttons = new ArrayList<>(SuggestionCommands.reviewButtons(suggestion.getThreadId(), emojis));
        buttons.add(Button.link(firstMessage.getJumpUrl(), "Open suggestion"));
        components.add(ActionRow.of(buttons));

        return new MessageCreateBuilder()
            .useComponentsV2(true)
            .setComponents(List.of(Container.of(components).withAccentColor(PENDING_COLOR)))
            // Unlike an embed, text in a component pings whoever it mentions
            .setAllowedMentions(List.of())
            .build();
    }

    /** The same card with the decision in place of the waiting text and the review buttons. */
    static MessageEditData decided(Container card, Outcome outcome, String reviewerId, Instant decidedAt, EmojiConfig emojis) {
        String status = outcome.emoji(emojis) + " **" + outcome.label + "** by <@" + reviewerId + "> " + relativeTime(decidedAt);

        List<ContainerChildComponent> components = new ArrayList<>();
        for (var component : card.getComponents()) {
            if (component.getUniqueId() == STATUS_ID) {
                components.add(TextDisplay.of(status).withUniqueId(STATUS_ID));
            } else if (component.getType() == Component.Type.ACTION_ROW) {
                components.add(decidedRow(component.asActionRow(), outcome));
            } else {
                components.add(component);
            }
        }

        return new MessageEditBuilder()
            .useComponentsV2(true)
            .setComponents(List.of(card.withComponents(components).withAccentColor(outcome.color)))
            .setAllowedMentions(List.of())
            .build();
    }

    private static ActionRow decidedRow(ActionRow row, Outcome outcome) {
        List<Button> buttons = new ArrayList<>();
        buttons.add(outcome.button());
        row.getButtons().stream().filter(button -> button.getStyle() == ButtonStyle.LINK).forEach(buttons::add);
        return ActionRow.of(buttons);
    }

    // A section can't be sent without its picture
    private static List<ContainerChildComponent> header(@Nullable User author, TextDisplay heading, TextDisplay byline) {
        String avatarUrl = author == null ? null : author.getEffectiveAvatarUrl();
        return avatarUrl == null || avatarUrl.isBlank()
            ? List.of(heading, byline)
            : List.of(Section.of(Thumbnail.fromUrl(avatarUrl), heading, byline));
    }

    private static String votes(Suggestion suggestion, EmojiConfig emojis) {
        int agrees = suggestion.getAgrees();
        int disagrees = suggestion.getDisagrees();
        int neutrals = suggestion.getNeutrals();

        String result;
        if (agrees + disagrees == 0) {
            result = "\u2B1B".repeat(BAR_LENGTH) + GAP + (neutrals == 0 ? "No votes yet" : "Only neutral votes");
        } else {
            // Rounded down, so 74.9% isn't shown as reaching a 75% requirement
            int percent = (int) (agrees * 100L / (agrees + disagrees));
            int filled = percent * BAR_LENGTH / 100;
            result = "\uD83D\uDFE9".repeat(filled) + "\u2B1B".repeat(BAR_LENGTH - filled) + GAP + "**" + percent + "%** agree";
        }

        return "### \uD83D\uDCCA Votes\n" + result + "\n"
            + voteCount("agree", emojis.getAgreeEmojiId(), agrees, agrees == 1 ? "agree" : "agrees") + GAP
            + voteCount("disagree", emojis.getDisagreeEmojiId(), disagrees, disagrees == 1 ? "disagree" : "disagrees") + GAP
            + voteCount("neutral", emojis.getNeutralEmojiId(), neutrals, "neutral");
    }

    private static String voteCount(String emojiName, @Nullable String emojiId, int count, String label) {
        return (emojiText(emojiName, emojiId, "") + " **" + count + "** " + label).strip();
    }

    private static String tagLine(List<ForumTag> tags) {
        if (tags.isEmpty()) {
            return "-# \uD83C\uDFF7\uFE0F No tags";
        }
        return "\uD83C\uDFF7\uFE0F " + tags.stream()
            .map(tag -> "`" + tag.getName().replace('`', '\'') + "`")
            .collect(Collectors.joining(" "));
    }

    private static String emojiText(String name, @Nullable String emojiId, String fallback) {
        Emoji emoji = SuggestionCommands.customEmoji(name, emojiId);
        return emoji == null ? fallback : emoji.getFormatted();
    }

    private static String relativeTime(Instant time) {
        return "<t:" + time.getEpochSecond() + ":R>";
    }

    /** Cuts at a space where there is one nearby, and closes a code block the cut left open. */
    static String shortenBody(String text, int maxLength) {
        if (text.length() <= maxLength) {
            return text;
        }

        String closing = "\n" + CODE_FENCE;
        String cut = shorten(text, maxLength - closing.length());
        int end = cut.length() - 1;
        for (int i = end; i > end - WORD_SEARCH && i > 0; i--) {
            if (Character.isWhitespace(cut.charAt(i))) {
                cut = cut.substring(0, i).stripTrailing() + "\u2026";
                break;
            }
        }

        boolean insideCodeBlock = cut.split(CODE_FENCE, -1).length % 2 == 0;
        return insideCodeBlock ? cut + closing : cut;
    }

    private static String shorten(String text, int maxLength) {
        if (text.length() <= maxLength) {
            return text;
        }
        int end = maxLength - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "\u2026";
    }
}
