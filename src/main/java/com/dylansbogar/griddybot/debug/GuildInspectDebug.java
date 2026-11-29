package com.dylansbogar.griddybot.debug;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.TimeUtil;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Standalone debug tool: lists a server's text channels, when each was created, whether Griddy can read its
 * history, and the dates of its first and latest message. Prints no message content.
 *
 * Usage: GuildInspectDebug <guildId>. Run via scripts/debug-timecapsule.ps1 -InspectGuild <guildId>.
 */
public class GuildInspectDebug {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: GuildInspectDebug <guildId>");
            System.exit(1);
        }
        String token = System.getenv("BOT_TOKEN");
        if (token == null || token.isBlank()) {
            System.err.println("BOT_TOKEN not set.");
            System.exit(1);
        }
        JDA jda = JDABuilder.createLight(token, GatewayIntent.GUILD_MESSAGES).build().awaitReady();
        try {
            inspect(jda, args[0]);
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            jda.shutdownNow();
        }
    }

    private static void inspect(JDA jda, String id) {
        // The ID may be a channel (most likely) or a whole server.
        GuildMessageChannel direct = jda.getChannelById(GuildMessageChannel.class, id);
        if (direct != null) {
            Guild g = direct.getGuild();
            System.out.println("That ID is a channel, in the server " + g.getName() + " (" + g.getId() + "), created "
                    + g.getTimeCreated().format(FMT) + " UTC");
            describe(g, direct);
            return;
        }

        String guildId = id;
        Guild guild = jda.getGuildById(guildId);
        if (guild == null) {
            System.out.println("Griddy is NOT in a server with id " + guildId + ". Servers Griddy is in:");
            jda.getGuilds().forEach(g -> System.out.println("  " + g.getName() + " (" + g.getId() + "), created "
                    + g.getTimeCreated().format(FMT) + " UTC"));
            // Minimal permissions to read history: View Channel + Read Message History (+ Send Messages for posting later).
            long perms = Permission.getRaw(Permission.VIEW_CHANNEL, Permission.MESSAGE_HISTORY, Permission.MESSAGE_SEND);
            System.out.println("\nInvite Griddy to the server first, then run this again. Invite link (needs Manage Server in the target server):");
            System.out.println("https://discord.com/oauth2/authorize?client_id=" + jda.getSelfUser().getId()
                    + "&scope=bot%20applications.commands&permissions=" + perms);
            return;
        }

        System.out.println("Server: " + guild.getName() + " (" + guild.getId() + ")");
        System.out.println("Created: " + guild.getTimeCreated().format(FMT) + " UTC (from its ID)");
        System.out.println("Members (approx): " + guild.getMemberCount());

        List<GuildMessageChannel> channels = new ArrayList<>();
        channels.addAll(guild.getTextChannels());
        channels.addAll(guild.getNewsChannels());
        System.out.println("Text/announcement channels: " + channels.size() + "\n");

        for (GuildMessageChannel ch : channels) {
            describe(guild, ch);
        }
    }

    private static void describe(Guild guild, GuildMessageChannel ch) {
        boolean canRead = guild.getSelfMember().hasPermission(ch, Permission.VIEW_CHANNEL, Permission.MESSAGE_HISTORY);
        String line = "#" + ch.getName() + " (" + ch.getId() + ")  created " + ch.getTimeCreated().format(FMT);
        if (!canRead) {
            System.out.println(line + "  | NO ACCESS (needs View Channel + Read Message History)");
            return;
        }
        try {
            List<Message> first = ch.getHistoryFromBeginning(1).complete().getRetrievedHistory();
            long latestId = ch.getLatestMessageIdLong();
            String firstTxt = first.isEmpty() ? "empty channel"
                    : "first message " + first.get(0).getTimeCreated().format(FMT);
            String lastTxt = latestId == 0 ? "" : ", latest " + toTime(latestId).format(FMT);
            System.out.println(line + "  | " + firstTxt + lastTxt);
        } catch (Exception e) {
            System.out.println(line + "  | error reading history: " + e.getMessage());
        }
    }

    private static OffsetDateTime toTime(long snowflake) {
        return TimeUtil.getTimeCreated(snowflake);
    }
}
