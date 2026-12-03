package com.dylansbogar.griddybot.commands;

import com.dylansbogar.griddybot.utils.TldrService;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;

import java.awt.Color;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

public class TldrCommand extends ListenerAdapter {
    private static final String GRIDDY_ICON_URL =
            "https://cdn-0.skin-tracker.com/images/fnskins/icon/fortnite-get-griddy-emote.png?ezimgfmt=rs:180x180/rscb10/ngcb10/notWebP";
    private static final Color TWITTER_COLOR = new Color(0x1DA1F2);
    private static final Color YOUTUBE_COLOR = new Color(0xFF0000);
    private static final Color DEFAULT_COLOR = new Color(0x5865F2);

    private final TldrService tldrService;
    private final Executor executor;

    public TldrCommand(TldrService tldrService) {
        this(tldrService, CompletableFuture::runAsync);
    }

    TldrCommand(TldrService tldrService, Executor executor) {
        this.tldrService = tldrService;
        this.executor = executor;
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (!event.getName().equals("tldr")) {
            return;
        }

        String content = event.getOption("content") != null
                ? event.getOption("content").getAsString()
                : "";
        String requesterName = event.getUser().getEffectiveName();

        event.deferReply().queue(hook -> executor.execute(() -> handle(hook, content, requesterName)));
    }

    private void handle(InteractionHook hook, String content, String requesterName) {
        try {
            TldrService.TldrResult result = tldrService.summarize(content);
            MessageEmbed embed = buildEmbed(result, requesterName);
            hook.sendMessageEmbeds(embed).queue();
        } catch (IllegalArgumentException e) {
            hook.sendMessage(e.getMessage()).setAllowedMentions(List.of()).queue();
        } catch (Exception e) {
            hook.sendMessage("Something went wrong while summarizing that.").setAllowedMentions(List.of()).queue();
        }
    }

    static MessageEmbed buildEmbed(TldrService.TldrResult result, String requesterName) {
        EmbedBuilder embed = new EmbedBuilder();
        embed.setAuthor("Griddy", null, GRIDDY_ICON_URL);
        Color accent = result.youtube() ? YOUTUBE_COLOR : (result.twitter() ? TWITTER_COLOR : DEFAULT_COLOR);
        embed.setColor(accent);

        String title = (result.title() == null || result.title().isBlank()) ? "TL;DR" : result.title().trim();
        title = truncate(title, MessageEmbed.TITLE_MAX_LENGTH);

        String sourceUrl = result.sourceUrl();
        if (result.link() && sourceUrl != null && sourceUrl.length() <= MessageEmbed.URL_MAX_LENGTH) {
            embed.setTitle(title, sourceUrl);
        } else {
            embed.setTitle(title);
        }

        embed.setDescription(truncate(result.summary(), MessageEmbed.DESCRIPTION_MAX_LENGTH));

        if (result.thumbnailUrl() != null && result.thumbnailUrl().length() <= MessageEmbed.URL_MAX_LENGTH) {
            embed.setThumbnail(result.thumbnailUrl());
        }

        String sourceLabel = result.link() ? hostLabel(sourceUrl) : "Pasted text";
        embed.setFooter(truncate("Requested by " + requesterName + " • " + sourceLabel, MessageEmbed.TEXT_MAX_LENGTH));
        return embed.build();
    }

    private static String hostLabel(String url) {
        if (url == null || url.isBlank()) {
            return "Link";
        }
        try {
            String host = URI.create(url).getHost();
            return host == null ? "Link" : host.replaceFirst("^www\\.", "");
        } catch (Exception e) {
            return "Link";
        }
    }

    private static String truncate(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength - 1) + "…";
    }
}
