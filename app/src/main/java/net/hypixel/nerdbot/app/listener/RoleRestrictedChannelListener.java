package net.hypixel.nerdbot.app.listener;

import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.ChannelFlag;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.entities.channel.unions.IPermissionContainerUnion;
import net.dv8tion.jda.api.events.channel.ChannelCreateEvent;
import net.dv8tion.jda.api.events.channel.ChannelDeleteEvent;
import net.dv8tion.jda.api.events.channel.update.ChannelUpdateParentEvent;
import net.dv8tion.jda.api.events.channel.update.ChannelUpdateFlagsEvent;
import net.dv8tion.jda.api.events.guild.override.GenericPermissionOverrideEvent;
import net.dv8tion.jda.api.events.guild.override.PermissionOverrideCreateEvent;
import net.dv8tion.jda.api.events.guild.override.PermissionOverrideDeleteEvent;
import net.dv8tion.jda.api.events.guild.override.PermissionOverrideUpdateEvent;
import net.dv8tion.jda.api.hooks.SubscribeEvent;
import net.hypixel.nerdbot.app.channel.ChannelAccess;
import net.hypixel.nerdbot.app.channel.RestrictedChannelGroups;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Keeps the role-restricted channel groups in step as channels and their permissions change. */
@Slf4j
public class RoleRestrictedChannelListener {

    private final GuildScope guildScope;
    private final RestrictedChannelGroups groups;
    private final ScheduledExecutorService scheduler;

    @Inject
    public RoleRestrictedChannelListener(GuildScope guildScope, RestrictedChannelGroups groups, ScheduledExecutorService scheduler) {
        this.guildScope = guildScope;
        this.groups = groups;
        this.scheduler = scheduler;
    }

    @SubscribeEvent
    public void onChannelCreate(ChannelCreateEvent event) {
        if (event.isFromGuild() && guildScope.isMainGuild(event.getGuild())) {
            refresh(event.getChannel().asGuildChannel());
        }
    }

    // A channel synced to its category takes the new category's permissions
    @SubscribeEvent
    public void onChannelParentUpdate(ChannelUpdateParentEvent event) {
        if (event.isFromGuild() && guildScope.isMainGuild(event.getGuild())) {
            refresh(event.getChannel().asGuildChannel());
        }
    }

    @SubscribeEvent
    public void onChannelFlagsUpdate(ChannelUpdateFlagsEvent event) {
        if (event.isFromGuild() && guildScope.isMainGuild(event.getGuild())
            && event.getOldValue().contains(ChannelFlag.OBFUSCATED) && !event.getNewValue().contains(ChannelFlag.OBFUSCATED)
            && event.getChannel() instanceof GuildChannel channel) {
            scheduler.schedule(() -> becameVisible(channel), ChannelAccess.VISIBILITY_UPDATE_DELAY.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    // A channel in a hidden category keeps its group until the category's roles can be read
    private void becameVisible(GuildChannel channel) {
        try {
            if (channel instanceof Category category) {
                category.getChannels().forEach(this::refresh);
            } else {
                refresh(channel);
            }
        } catch (RuntimeException exception) {
            log.error("Couldn't refresh the role-restricted group of channel {} after it became visible", channel.getId(), exception);
        }
    }

    @SubscribeEvent
    public void onChannelDelete(ChannelDeleteEvent event) {
        if (event.isFromGuild() && guildScope.isMainGuild(event.getGuild()) && RestrictedChannelGroups.isTracked(event.getChannel().asGuildChannel())) {
            groups.forget(event.getChannel().asGuildChannel());
        }
    }

    @SubscribeEvent
    public void onPermissionOverrideCreate(PermissionOverrideCreateEvent event) {
        overridesChanged(event);
    }

    @SubscribeEvent
    public void onPermissionOverrideUpdate(PermissionOverrideUpdateEvent event) {
        overridesChanged(event);
    }

    @SubscribeEvent
    public void onPermissionOverrideDelete(PermissionOverrideDeleteEvent event) {
        overridesChanged(event);
    }

    private void overridesChanged(GenericPermissionOverrideEvent event) {
        if (guildScope.isMainGuild(event.getGuild())) {
            permissionsChanged(event.getChannel());
        }
    }

    /** A category's permissions reach the channels synced to it, so each of its channels is rechecked. */
    void permissionsChanged(IPermissionContainerUnion channel) {
        if (channel.getType() == ChannelType.CATEGORY) {
            channel.asCategory().getChannels().forEach(this::refresh);
        } else {
            refresh(channel);
        }
    }

    private void refresh(GuildChannel channel) {
        if (RestrictedChannelGroups.isTracked(channel)) {
            groups.refresh(channel);
        }
    }
}
