package net.hypixel.nerdbot.discord;

import net.hypixel.nerdbot.marmalade.discord.DiscordRejectionInterceptor;
import net.hypixel.nerdbot.marmalade.resilience.DiscordRejectionCounter;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.Test;

import java.time.Clock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscordHttpClientTest {

    @Test
    void keepsJdasHttpDefaultsAndAddsTheRejectionInterceptor() {
        OkHttpClient client = AbstractDiscordBot.discordHttpClientBuilder(new DiscordRejectionCounter(Clock.systemUTC())).build();

        assertEquals(25, client.dispatcher().getMaxRequestsPerHost());
        assertTrue(client.interceptors().stream().anyMatch(DiscordRejectionInterceptor.class::isInstance));
    }
}
