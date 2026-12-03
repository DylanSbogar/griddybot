package com.dylansbogar.griddybot.commands;

import com.dylansbogar.griddybot.utils.ContentExtractorService;
import com.dylansbogar.griddybot.utils.TldrService;
import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;

import java.awt.Color;
import java.net.URI;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
public class TldrCommand extends ListenerAdapter {
    private static final String GRIDDY_ICON_URL =
            "https://cdn-0.skin-tracker.com/images/fnskins/icon/fortnite-get-griddy-emote.png?ezimgfmt=rs:180x180/rscb10/ngcb10/notWebP";
    private static final Color TWITTER_COLOR = new Color(0x1DA1F2);
    private static final Color YOUTUBE_COLOR = new Color(0xFF0000);
    private static final Color DEFAULT_COLOR = new Color(0x5865F2);
    private static final String FALLBACK_ERROR = "Something went wrong while summarizing that.";

    private static final Executor DEFAULT_EXECUTOR = createWorkerPool();

    private final TldrService tldrService;
    private final Executor executor;

    public TldrCommand(TldrService tldrService) {
        this(tldrService, DEFAULT_EXECUTOR);
    }

    TldrCommand(TldrService tldrService, Executor executor) {
        this.tldrService = tldrService;
        this.executor = executor;
    }

    private static Executor createWorkerPool() {
        AtomicInteger counter = new AtomicInteger(1);
        return Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "tldr-worker-" + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (!event.getName().equals("tldr")) {
            return;
        }

        String content = event.getOption("content") != null
                ? event.getOption("content").getAsString()
                : "";
        String query = event.getOption("query") != null
                ? event.getOption("query").getAsString()
                : null;
        String requesterName = event.getUser().getEffectiveName();

        event.deferReply().queue(
                hook -> executor.execute(() -> handle(hook, content, query, requesterName)),
                err -> log.warn("Failed to defer /tldr reply: {}", err.getMessage())
        );
    }

    private void handle(InteractionHook hook, String content, String query, String requesterName) {
        try {
            TldrService.TldrResult result = tldrService.summarize(content, query);
            MessageEmbed embed = buildEmbed(result, requesterName);
            hook.sendMessageEmbeds(embed).queue(
                    null,
                    err -> log.warn("Failed to send /tldr embed reply: {}", err.getMessage())
            );
        } catch (IllegalArgumentException e) {
            sendError(hook, e.getMessage());
        } catch (Exception e) {
            log.warn("Unexpected error while handling /tldr", e);
            sendError(hook, FALLBACK_ERROR);
        }
    }

    private static void sendError(InteractionHook hook, String rawMessage) {
        String safeMessage = (rawMessage == null || rawMessage.isBlank())
                ? FALLBACK_ERROR
                : truncate(rawMessage.trim(), Message.MAX_CONTENT_LENGTH);
        try {
            hook.sendMessage(safeMessage)
                    .setAllowedMentions(List.of())
                    .queue(
                            null,
                            err -> log.warn("Failed to send /tldr error reply: {}", err.getMessage())
                    );
        } catch (Exception e) {
            log.warn("Failed to build /tldr error reply", e);
        }
    }

    static MessageEmbed buildEmbed(TldrService.TldrResult result, String requesterName) {
        EmbedBuilder embed = new EmbedBuilder();
        embed.setAuthor("Griddy", null, GRIDDY_ICON_URL);
        Color accent = result.youtube() ? YOUTUBE_COLOR : (result.twitter() ? TWITTER_COLOR : DEFAULT_COLOR);
        embed.setColor(accent);

        String title = (result.title() == null || result.title().isBlank()) ? "TL;DR" : result.title().trim();
        title = truncate(title, MessageEmbed.TITLE_MAX_LENGTH);

        String validSourceUrl = result.link() ? ContentExtractorService.validHttpUrl(result.sourceUrl()) : null;
        if (validSourceUrl != null) {
            try {
                embed.setTitle(title, validSourceUrl);
            } catch (IllegalArgumentException e) {
                log.debug("Dropping invalid embed title URL {}: {}", validSourceUrl, e.getMessage());
                embed.setTitle(title);
            }
        } else {
            embed.setTitle(title);
        }

        String description = result.summary();
        if (result.query() != null && !result.query().isBlank()) {
            description = "> *" + result.query() + "*\n\n" + description;
        }
        embed.setDescription(truncate(description, MessageEmbed.DESCRIPTION_MAX_LENGTH));

        String validThumbUrl = ContentExtractorService.validHttpUrl(result.thumbnailUrl());
        if (validThumbUrl != null) {
            try {
                embed.setThumbnail(validThumbUrl);
            } catch (IllegalArgumentException e) {
                log.debug("Dropping invalid embed thumbnail URL {}: {}", validThumbUrl, e.getMessage());
            }
        }

        String sourceLabel = result.link() ? hostLabel(result.sourceUrl()) : "Pasted text";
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
