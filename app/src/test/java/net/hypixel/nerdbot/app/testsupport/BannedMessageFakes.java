package net.hypixel.nerdbot.app.testsupport;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageType;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.entities.channel.unions.GuildMessageChannelUnion;
import net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.hypixel.nerdbot.discord.testsupport.CallRecorder;
import net.hypixel.nerdbot.discord.testsupport.Fakes;

import java.util.HashMap;
import java.util.Map;
import java.lang.reflect.Proxy;

import static net.hypixel.nerdbot.app.testsupport.MemberFakes.MAIN_GUILD_ID;

/** A JDA 6 ban-race message: it has a member, but that member is no longer in the guild cache. */
public final class BannedMessageFakes {

    private BannedMessageFakes() {
    }

    public static MessageReceivedEvent event(CallRecorder recorder, Member member, String channelId, Map<String, Object> extraMessageAnswers) {
        Guild guild = Fakes.of(Guild.class, Map.of(
            "getId", MAIN_GUILD_ID,
            "getMemberById", (CallRecorder.Answer) arguments -> null));
        MessageChannel channel = (MessageChannel) Proxy.newProxyInstance(BannedMessageFakes.class.getClassLoader(),
            new Class<?>[]{GuildMessageChannelUnion.class, MessageChannelUnion.class}, (self, method, arguments) -> switch (method.getName()) {
                case "getId" -> channelId;
                case "getType" -> ChannelType.TEXT;
                case "getGuild" -> guild;
                case "toString" -> "Banned message channel";
                case "hashCode" -> System.identityHashCode(self);
                case "equals" -> self == arguments[0];
                default -> method.getReturnType().isPrimitive() ? primitiveDefault(method.getReturnType()) : null;
            });
        Map<String, Object> answers = new HashMap<>(Map.of(
            "getId", "5",
            "getIdLong", 5L,
            "getChannel", channel,
            "getAuthor", member.getUser(),
            "getMember", member,
            "getType", MessageType.DEFAULT,
            "isWebhookMessage", false));
        answers.putAll(extraMessageAnswers);
        Message message = recorder.fake(Message.class, answers);
        return new MessageReceivedEvent(Fakes.of(JDA.class, Map.of()), 0, message);
    }

    private static Object primitiveDefault(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        return 0;
    }
}
