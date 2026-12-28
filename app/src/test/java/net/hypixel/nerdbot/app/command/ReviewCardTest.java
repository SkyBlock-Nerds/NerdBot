package net.hypixel.nerdbot.app.command;

import net.dv8tion.jda.api.components.Component;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.container.Container;
import net.dv8tion.jda.api.components.section.Section;
import net.dv8tion.jda.api.components.textdisplay.TextDisplay;
import net.dv8tion.jda.api.components.utils.ComponentIterator;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageReaction;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.entities.channel.forums.ForumTag;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.dv8tion.jda.api.utils.messages.MessageEditData;
import net.hypixel.nerdbot.app.config.NerdBotConfig;
import net.hypixel.nerdbot.app.suggestion.Suggestion;
import net.hypixel.nerdbot.discord.config.EmojiConfig;
import net.hypixel.nerdbot.discord.testsupport.CallRecorder;
import net.hypixel.nerdbot.discord.testsupport.Fakes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.AGREE;
import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.DISAGREE;
import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.NEUTRAL;
import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.NOW;
import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.config;
import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.reaction;
import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.tag;
import static net.hypixel.nerdbot.app.testsupport.SuggestionFixtures.thread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewCardTest {

    private static final String THREAD = "1100000000000000042";
    private static final String AUTHOR = "1100000000000000500";
    private static final String REVIEWER = "1100000000000000001";
    private static final String AVATAR = "https://cdn.discordapp.com/embed/avatars/1.png";
    private static final Instant DECIDED = NOW.plusHours(1).toInstant();
    private static final User USER = Fakes.of(User.class, Map.of("getId", AUTHOR, "getEffectiveAvatarUrl", AVATAR));

    private final NerdBotConfig config = config("10");

    @Test
    void aWaitingCardShowsTheSuggestionItsVotesAndTheButtons() {
        MessageCreateData message = pending("Better sacks", "Please add this", USER, List.of(tag("Bug"), tag("Quality of Life")),
            reaction(AGREE, 5), reaction(DISAGREE, 1), reaction(NEUTRAL, 2));

        assertTrue(message.isUsingComponentsV2());
        assertTrue(message.getAllowedMentions().isEmpty(), "quoted text can't ping anyone");
        Container card = message.getComponents().getFirst().asContainer();
        assertEquals(ReviewCard.PENDING_COLOR, card.getAccentColorRaw());
        assertEquals(List.of(Component.Type.SECTION, Component.Type.TEXT_DISPLAY, Component.Type.SEPARATOR, Component.Type.TEXT_DISPLAY,
                Component.Type.SEPARATOR, Component.Type.TEXT_DISPLAY, Component.Type.TEXT_DISPLAY, Component.Type.SEPARATOR,
                Component.Type.TEXT_DISPLAY, Component.Type.ACTION_ROW),
            card.getComponents().stream().map(Component::getType).toList());

        Section header = card.getComponents().getFirst().asSection();
        assertEquals(AVATAR, header.getAccessory().asThumbnail().getUrl());
        String text = text(card);
        assertTrue(text.contains("## Better sacks"));
        assertTrue(text.contains("Suggested by <@" + AUTHOR + ">"));
        assertTrue(text.contains("**Waiting for review**"));
        assertTrue(text.contains("Please add this"));
        assertTrue(text.contains("\uD83D\uDFE9".repeat(8) + "\u2B1B\u2B1B\u2003**83%** agree"));
        assertTrue(text.contains("<:agree:900> **5** agrees\u2003<:disagree:901> **1** disagree\u2003<:neutral:902> **2** neutral"));
        assertTrue(text.contains("`Bug` `Quality of Life`"));
        assertTrue(text.contains("Suggestion ID: " + THREAD));
        assertEquals(List.of("Greenlit", "Deny w/o Locking", "Lock", "Open suggestion"), buttonLabels(card));
    }

    @ParameterizedTest
    @EnumSource(ReviewCard.Outcome.class)
    void aDecisionReplacesTheStatusColourAndReviewButtonsOnly(ReviewCard.Outcome outcome) {
        Container before = card(pending("Better sacks", "Please add this", USER, List.of(tag("Bug")), reaction(AGREE, 5)));

        MessageEditData edit = decide(before, outcome);

        assertTrue(edit.isUsingComponentsV2());
        assertTrue(edit.getAllowedMentions().isEmpty());
        Container after = edit.getComponents().getFirst().asContainer();
        assertEquals(outcome.color, after.getAccentColorRaw());
        assertEquals(List.of(outcome.label, "Open suggestion"), buttonLabels(after));
        Button done = after.getComponents().getLast().asActionRow().getButtons().getFirst();
        assertTrue(done.isDisabled());
        assertEquals("suggestion-review-completed", done.getCustomId());
        assertTrue(text(after).contains("**" + outcome.label + "** by <@" + REVIEWER + "> <t:" + DECIDED.getEpochSecond() + ":R>"));
        assertFalse(text(after).contains("Waiting for review"));
        assertEquals(unchangedText(before), unchangedText(after));
        assertEquals(AVATAR, after.getComponents().getFirst().asSection().getAccessory().asThumbnail().getUrl());
    }

    @Test
    void theLongestSuggestionFitsBeforeAndAfterADecision() {
        // Escaping doubles this title, and every tag is as long as Discord allows
        List<ForumTag> tags = List.of(tag("t".repeat(20)), tag("u".repeat(20)), tag("v".repeat(20)), tag("w".repeat(20)), tag("x".repeat(20)));
        for (String word : List.of("word ", "x", "\uD83D\uDE00", "```\ncode\n")) {
            Container waiting = card(pending("*".repeat(100), word.repeat(4_000 / word.length()), USER, tags,
                reaction(AGREE, 99_999), reaction(DISAGREE, 99_999), reaction(NEUTRAL, 99_999)));

            assertWithinLimits(waiting);
            assertTrue(text(waiting).contains(ReviewCard.SHORTENED));
            for (ReviewCard.Outcome outcome : ReviewCard.Outcome.values()) {
                assertWithinLimits(decide(waiting, outcome).getComponents().getFirst().asContainer());
            }
        }
    }

    @Test
    void aShortenedBodyEndsOnAWordAndClosesItsCodeBlock() {
        assertEquals("short", ReviewCard.shortenBody("short", 50));
        assertEquals("one two\u2026", ReviewCard.shortenBody("one two three four", 15));

        String code = ReviewCard.shortenBody("```\n" + "code ".repeat(100), 60);
        assertTrue(code.length() <= 60);
        assertTrue(code.endsWith("\u2026\n```"), code);

        String emoji = ReviewCard.shortenBody("\uD83D\uDE00".repeat(50), 20);
        assertFalse(Character.isHighSurrogate(emoji.charAt(emoji.indexOf('\u2026') - 1)), "an emoji isn't cut in half");
    }

    @Test
    void noVotesTagsOrTextAreSaidRatherThanLeftBlank() {
        String text = text(card(pending("Better sacks", "  ", USER, List.of())));

        assertTrue(text.contains("No votes yet"));
        assertTrue(text.contains("**0** agrees"));
        assertTrue(text.contains("No tags"));
        assertTrue(text.contains(ReviewCard.NO_TEXT));
        assertFalse(text.contains(ReviewCard.SHORTENED));
    }

    @Test
    void neutralVotesAloneHaveNoPercentage() {
        String text = text(card(pending("Better sacks", "Text", USER, List.of(), reaction(NEUTRAL, 3))));

        assertTrue(text.contains("Only neutral votes"));
        assertFalse(text.contains("%"));
    }

    // Rounding up would show a suggestion as meeting a requirement it misses
    @ParameterizedTest
    @CsvSource({"749, 251, 74, 7", "999, 1, 99, 9", "29, 71, 29, 2", "10, 0, 100, 10", "0, 10, 0, 0"})
    void thePercentageRoundsDown(int agrees, int disagrees, int percent, int filled) {
        String text = text(card(pending("Better sacks", "Text", USER, List.of(), reaction(AGREE, agrees), reaction(DISAGREE, disagrees))));

        assertTrue(text.contains("\uD83D\uDFE9".repeat(filled) + "\u2B1B".repeat(10 - filled) + "\u2003**" + percent + "%** agree"), text);
    }

    @Test
    void aMissingAuthorOrPictureLeavesOutThePicture() {
        Container noAuthor = card(pending("Better sacks", "Text", null, List.of()));
        assertEquals(Component.Type.TEXT_DISPLAY, noAuthor.getComponents().getFirst().getType());
        assertTrue(text(noAuthor).contains("Suggested by an unknown user"));

        Container noPicture = card(pending("Better sacks", "Text", Fakes.of(User.class, Map.of("getId", AUTHOR, "getEffectiveAvatarUrl", "")), List.of()));
        assertEquals(Component.Type.TEXT_DISPLAY, noPicture.getComponents().getFirst().getType());
        assertTrue(text(noPicture).contains("<@" + AUTHOR + ">"));
    }

    @Test
    void markdownInATitleOrTagIsShownAsTyped() {
        String text = text(card(pending("**Loud** title", "Text", USER, List.of(tag("a`b")))));

        assertTrue(text.contains("## \\*\\*Loud\\*\\* title"), text);
        assertTrue(text.contains("`a'b`"));
    }

    @Test
    void aServerWithoutCustomEmojiStillGetsReadableText() {
        config.getEmojiConfig().setAgreeEmojiId("");
        config.getEmojiConfig().setGreenlitEmojiId("");
        config.getEmojiConfig().setDisagreeEmojiId("");
        Container waiting = card(pending("Better sacks", "Text", USER, List.of()));

        assertTrue(text(waiting).contains("\n**0** agrees\u2003**0** disagrees"));
        assertTrue(text(decide(waiting, ReviewCard.Outcome.GREENLIT).getComponents().getFirst().asContainer()).contains("\u2705 **Greenlit**"));
        assertTrue(text(decide(waiting, ReviewCard.Outcome.DENIED).getComponents().getFirst().asContainer()).contains("\u274C **Denied**"));
    }

    private MessageCreateData pending(String title, String content, User author, List<ForumTag> tags, MessageReaction... reactions) {
        Map<String, Object> message = new HashMap<>(Map.of(
            "getIdLong", Long.parseLong(THREAD),
            "getTimeCreated", NOW,
            "getReactions", List.of(reactions),
            "getJumpUrl", "https://discord.com/channels/1/" + THREAD + "/" + THREAD,
            "getContentRaw", content));
        message.put("getAuthor", author);
        Message first = Fakes.of(Message.class, message);

        ThreadChannel template = thread(new CallRecorder(), Long.parseLong(THREAD), "10");
        ThreadChannel thread = Fakes.of(ThreadChannel.class, Map.of("getId", THREAD, "getIdLong", Long.parseLong(THREAD), "getName", title,
            "getParentChannel", template.getParentChannel(), "getGuild", template.getGuild(), "getAppliedTags", tags));
        return ReviewCard.pending(Suggestion.of(thread, Suggestion.ChannelType.NORMAL, first, config), first, tags, config.getEmojiConfig());
    }

    private MessageEditData decide(Container card, ReviewCard.Outcome outcome) {
        EmojiConfig emojis = config.getEmojiConfig();
        return ReviewCard.decided(card, outcome, REVIEWER, DECIDED, emojis);
    }

    private static Container card(MessageCreateData message) {
        return message.getComponents().getFirst().asContainer();
    }

    private static void assertWithinLimits(Container card) {
        int length = texts(card).stream().mapToInt(text -> text.getContent().length()).sum();
        assertTrue(length <= Message.MAX_CONTENT_LENGTH_COMPONENT_V2, "text is " + length + " long");
        assertTrue(ComponentIterator.createStream(List.of(card)).count() <= Message.MAX_COMPONENT_COUNT_IN_COMPONENT_TREE);
    }

    private static List<TextDisplay> texts(Container card) {
        return ComponentIterator.createStream(List.of(card)).filter(TextDisplay.class::isInstance).map(TextDisplay.class::cast).toList();
    }

    private static String text(Container card) {
        return texts(card).stream().map(TextDisplay::getContent).collect(Collectors.joining("\n"));
    }

    private static List<String> unchangedText(Container card) {
        return texts(card).stream().filter(text -> text.getUniqueId() != ReviewCard.STATUS_ID).map(TextDisplay::getContent).toList();
    }

    private static List<String> buttonLabels(Container card) {
        return card.getComponents().getLast().asActionRow().getButtons().stream().map(Button::getLabel).toList();
    }
}
