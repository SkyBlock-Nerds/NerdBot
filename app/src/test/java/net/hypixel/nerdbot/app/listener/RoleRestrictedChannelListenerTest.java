package net.hypixel.nerdbot.app.listener;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.ChannelFlag;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.entities.channel.unions.ChannelUnion;
import net.dv8tion.jda.api.entities.channel.unions.IPermissionContainerUnion;
import net.dv8tion.jda.api.events.channel.update.ChannelUpdateFlagsEvent;
import net.hypixel.nerdbot.app.channel.ChannelAccess;
import net.hypixel.nerdbot.app.channel.RestrictedChannelGroups;
import net.hypixel.nerdbot.app.config.NerdBotConfig;
import net.hypixel.nerdbot.app.testsupport.ChannelFakes;
import net.hypixel.nerdbot.app.testsupport.FakeConfigStore;
import net.hypixel.nerdbot.discord.config.objects.RoleRestrictedChannelGroup;
import net.hypixel.nerdbot.discord.testsupport.Fakes;
import net.hypixel.nerdbot.discord.testsupport.ManualScheduledExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static net.hypixel.nerdbot.app.testsupport.MemberFakes.MAIN_GUILD_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RoleRestrictedChannelListenerTest {

    private final NerdBotConfig config = new NerdBotConfig();
    private final ManualScheduledExecutor scheduler = new ManualScheduledExecutor();
    private final List<String> refreshed = new ArrayList<>();
    private final RestrictedChannelGroups groups = new RestrictedChannelGroups(() -> config, new FakeConfigStore(config)) {
        @Override
        public synchronized boolean refresh(GuildChannel channel) {
            refreshed.add(channel.getId());
            return false;
        }
    };
    private final RoleRestrictedChannelListener listener = new RoleRestrictedChannelListener(new GuildScope(() -> config), groups, scheduler);

    private static GuildChannel channel(String id, ChannelType type) {
        return Fakes.of(GuildChannel.class, Map.of("getId", id, "getType", type));
    }

    @Test
    void aChannelsOwnPermissionChangeRechecksIt() {
        listener.permissionsChanged(Fakes.of(IPermissionContainerUnion.class, Map.of("getId", "10", "getType", ChannelType.TEXT)));

        assertEquals(List.of("10"), refreshed);
    }

    @Test
    void aCategorysPermissionChangeRechecksItsTrackedChannels() {
        Category category = Fakes.of(Category.class, Map.of("getChannels", List.of(
            channel("10", ChannelType.TEXT), channel("11", ChannelType.VOICE), channel("12", ChannelType.FORUM), channel("13", ChannelType.STAGE))));

        listener.permissionsChanged(Fakes.of(IPermissionContainerUnion.class, Map.of(
            "getId", "1", "getType", ChannelType.CATEGORY, "asCategory", category)));

        assertEquals(List.of("10", "11", "12"), refreshed);
    }

    @Test
    void untrackedChannelsAreNotRechecked() {
        listener.permissionsChanged(Fakes.of(IPermissionContainerUnion.class, Map.of("getId", "10", "getType", ChannelType.STAGE)));

        assertEquals(List.of(), refreshed);
    }

    @Test
    void aPermissionChangeForAChannelHiddenFromTheBotKeepsItsGroup() {
        ChannelFakes discord = new ChannelFakes();
        NerdBotConfig configured = new NerdBotConfig();
        configured.getChannelConfig().setRoleRestrictedChannelGroups(List.of(new RoleRestrictedChannelGroup(
            "staff-channels", "Staff Channels", new String[]{"10"}, new String[]{"10"}, 5, 2, 1, 30, true)));
        RestrictedChannelGroups realGroups = new RestrictedChannelGroups(() -> configured, new FakeConfigStore(configured));
        RoleRestrictedChannelListener realListener = new RoleRestrictedChannelListener(new GuildScope(() -> configured), realGroups, scheduler);
        discord.channelHiddenFromBot("10");
        IPermissionContainerUnion[] hidden = new IPermissionContainerUnion[1];
        hidden[0] = Fakes.of(IPermissionContainerUnion.class, Map.of(
            "getId", "10",
            "getName", "___hidden___",
            "getType", ChannelType.TEXT,
            "getGuild", discord.guild(),
            "getPermissionContainer", (net.hypixel.nerdbot.discord.testsupport.CallRecorder.Answer) args -> hidden[0]));

        realListener.permissionsChanged(hidden[0]);

        assertEquals(List.of("10"), List.of(configured.getChannelConfig().getRoleRestrictedChannelGroups().getFirst().getChannelIds()));
    }

    /** The flags event against real groups, with the channel's data arriving after the event as it does from JDA. */
    @Nested
    class Visibility {

        private final ChannelFakes discord = new ChannelFakes();
        private final Role staff = discord.addRole("10", "Staff");
        private final Role alpha = discord.addRole("11", "Alpha");
        private final NerdBotConfig configured = new NerdBotConfig();
        private final FakeConfigStore store = new FakeConfigStore(configured);
        private final RoleRestrictedChannelListener realListener = new RoleRestrictedChannelListener(
            new GuildScope(() -> configured), new RestrictedChannelGroups(() -> configured, store), scheduler);
        private final AtomicReference<TextChannel> state = new AtomicReference<>();
        private final TextChannel channel = ChannelFakes.changing(TextChannel.class, state::get, ChannelUnion.class);

        @BeforeEach
        void setUp() {
            configured.setGuildId(MAIN_GUILD_ID);
            configured.getChannelConfig().setAutoManageRoleRestrictedChannels(true);
            configured.getChannelConfig().setRoleRestrictedChannelGroups(List.of(new RoleRestrictedChannelGroup(
                "staff-channels", "Staff Channels", new String[]{"100"}, new String[]{"10"}, 5, 2, 1, 30, true)));
        }

        @Test
        void aChannelThatBecomesVisibleIsPlacedOnceItsOverridesArrive() {
            TextChannel beforeOverrides = discord.channelHiddenFromBot("100");
            state.set(beforeOverrides);

            realListener.onChannelFlagsUpdate(flags(channel, true, false));
            discord.remove(beforeOverrides);
            state.set(discord.hiddenChannel("100", alpha));
            scheduler.advance(ChannelAccess.VISIBILITY_UPDATE_DELAY);

            assertEquals(Map.of("alpha-channels", List.of("100")), groupedChannels());
        }

        @Test
        void aBotThatAlreadyPassesThePermissionCheckDoesNotDropTheChannel() {
            // An administrator can view the channel straight away, while its only override is still the hidden one
            state.set(discord.hiddenChannel("100"));

            realListener.onChannelFlagsUpdate(flags(channel, true, false));

            assertEquals(Map.of("staff-channels", List.of("100")), groupedChannels());
            state.set(discord.hiddenChannel("100", staff));
            scheduler.advance(ChannelAccess.VISIBILITY_UPDATE_DELAY);
            assertEquals(Map.of("staff-channels", List.of("100")), groupedChannels());
            assertEquals(0, store.saves());
        }

        @Test
        void aCategoryThatBecomesVisibleRechecksItsChannels() {
            AtomicReference<Category> categoryState = new AtomicReference<>(discord.categoryHiddenFromBot("50"));
            Category category = ChannelFakes.changing(Category.class, categoryState::get, ChannelUnion.class);
            TextChannel child = discord.hiddenChannelIn("100", category, staff);

            realListener.onChannelFlagsUpdate(flags(category, true, false));
            discord.remove(categoryState.get());
            categoryState.set(discord.hiddenCategory("50", List.of(child), alpha));
            scheduler.advance(ChannelAccess.VISIBILITY_UPDATE_DELAY);

            assertEquals(Map.of("alpha-staff-channels", List.of("100")), groupedChannels());
        }

        @Test
        void aChannelThatBecomesHiddenIsLeftAlone() {
            // Its overrides are readable and differ from the group, so any refresh would move it
            state.set(discord.hiddenChannel("100", alpha));

            realListener.onChannelFlagsUpdate(flags(channel, false, true));
            scheduler.advance(ChannelAccess.VISIBILITY_UPDATE_DELAY);

            assertEquals(Map.of("staff-channels", List.of("100")), groupedChannels());
            assertEquals(0, store.saves());
        }

        private ChannelUpdateFlagsEvent flags(GuildChannel updated, boolean wasHidden, boolean isHidden) {
            return new ChannelUpdateFlagsEvent(Fakes.of(JDA.class, Map.of()), 0, updated, flagSet(wasHidden), flagSet(isHidden));
        }

        private EnumSet<ChannelFlag> flagSet(boolean hidden) {
            return hidden ? EnumSet.of(ChannelFlag.OBFUSCATED) : EnumSet.noneOf(ChannelFlag.class);
        }

        private Map<String, List<String>> groupedChannels() {
            return configured.getChannelConfig().getRoleRestrictedChannelGroups().stream()
                .collect(Collectors.toMap(RoleRestrictedChannelGroup::getIdentifier, group -> List.of(group.getChannelIds())));
        }
    }
}
