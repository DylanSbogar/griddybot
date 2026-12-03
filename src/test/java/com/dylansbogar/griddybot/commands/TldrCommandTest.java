package com.dylansbogar.griddybot.commands;

import com.dylansbogar.griddybot.utils.ContentExtractorService;
import com.dylansbogar.griddybot.utils.TldrService;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction;
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.awt.Color;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TldrCommandTest {

    @Test
    @SuppressWarnings("unchecked")
    void postsEmbedWithTitleLinkAndSummary() {
        TldrService service = mock(TldrService.class);
        SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
        User user = mock(User.class);
        OptionMapping content = mock(OptionMapping.class);
        ReplyCallbackAction deferral = mock(ReplyCallbackAction.class);
        InteractionHook hook = mock(InteractionHook.class);
        WebhookMessageCreateAction<Message> replyAction = mock(WebhookMessageCreateAction.class);

        when(event.getName()).thenReturn("tldr");
        when(event.getUser()).thenReturn(user);
        when(user.getEffectiveName()).thenReturn("Brodey");
        when(event.getOption("content")).thenReturn(content);
        when(content.getAsString()).thenReturn("https://x.com/alice/status/123");
        when(event.deferReply()).thenReturn(deferral);
        doAnswer(invocation -> {
            Consumer<InteractionHook> callback = invocation.getArgument(0);
            callback.accept(hook);
            return null;
        }).when(deferral).queue(any(Consumer.class));

        when(service.summarize("https://x.com/alice/status/123"))
                .thenReturn(new TldrService.TldrResult(
                        "Tweet by Alice (@alice)",
                        "- Point one\n- Point two",
                        "https://x.com/alice/status/123",
                        "https://pbs.twimg.com/avatar.jpg",
                        ContentExtractorService.SourceKind.TWITTER,
                        true
                ));
        when(hook.sendMessageEmbeds(any(MessageEmbed.class))).thenReturn(replyAction);

        new TldrCommand(service, Runnable::run).onSlashCommandInteraction(event);

        ArgumentCaptor<MessageEmbed> captor = ArgumentCaptor.forClass(MessageEmbed.class);
        verify(hook).sendMessageEmbeds(captor.capture());
        verify(replyAction).queue();

        MessageEmbed embed = captor.getValue();
        assertEquals("Tweet by Alice (@alice)", embed.getTitle());
        assertEquals("https://x.com/alice/status/123", embed.getUrl());
        assertEquals("- Point one\n- Point two", embed.getDescription());
        assertEquals(new Color(0x1DA1F2), embed.getColor());
        assertNotNull(embed.getThumbnail());
        assertEquals("https://pbs.twimg.com/avatar.jpg", embed.getThumbnail().getUrl());
        assertNotNull(embed.getFooter());
        assertEquals("Requested by Brodey • x.com", embed.getFooter().getText());
    }

    @Test
    void buildsPastedTextEmbedWithoutSourceUrl() {
        MessageEmbed embed = TldrCommand.buildEmbed(
                new TldrService.TldrResult("TL;DR", "- Summary bullet", null, null,
                        ContentExtractorService.SourceKind.WEB, false),
                "Dylan"
        );

        assertEquals("TL;DR", embed.getTitle());
        assertNull(embed.getUrl());
        assertNull(embed.getThumbnail());
        assertEquals("- Summary bullet", embed.getDescription());
        assertNotNull(embed.getFooter());
        assertEquals("Requested by Dylan • Pasted text", embed.getFooter().getText());
    }

    @Test
    void buildsYouTubeEmbedWithRedAccentAndThumbnail() {
        MessageEmbed embed = TldrCommand.buildEmbed(
                new TldrService.TldrResult(
                        "How Factorio Works",
                        "- Explains belts and bots",
                        "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                        "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                        ContentExtractorService.SourceKind.YOUTUBE,
                        true
                ),
                "Dylan"
        );

        assertEquals("How Factorio Works", embed.getTitle());
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", embed.getUrl());
        assertEquals(new Color(0xFF0000), embed.getColor());
        assertNotNull(embed.getThumbnail());
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", embed.getThumbnail().getUrl());
        assertNotNull(embed.getFooter());
        assertEquals("Requested by Dylan • youtube.com", embed.getFooter().getText());
    }

    @Test
    @SuppressWarnings("unchecked")
    void surfacesValidationAndFetchErrorsCleanly() {
        TldrService service = mock(TldrService.class);
        SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
        User user = mock(User.class);
        OptionMapping content = mock(OptionMapping.class);
        ReplyCallbackAction deferral = mock(ReplyCallbackAction.class);
        InteractionHook hook = mock(InteractionHook.class);
        WebhookMessageCreateAction<Message> replyAction = mock(WebhookMessageCreateAction.class);

        when(event.getName()).thenReturn("tldr");
        when(event.getUser()).thenReturn(user);
        when(user.getEffectiveName()).thenReturn("Dylan");
        when(event.getOption("content")).thenReturn(content);
        when(content.getAsString()).thenReturn("http://localhost/admin");
        when(event.deferReply()).thenReturn(deferral);
        doAnswer(invocation -> {
            Consumer<InteractionHook> callback = invocation.getArgument(0);
            callback.accept(hook);
            return null;
        }).when(deferral).queue(any(Consumer.class));

        when(service.summarize("http://localhost/admin"))
                .thenThrow(new IllegalArgumentException("Private or local network links are not allowed."));
        when(hook.sendMessage("Private or local network links are not allowed.")).thenReturn(replyAction);
        when(replyAction.setAllowedMentions(anyList())).thenReturn(replyAction);

        new TldrCommand(service, Runnable::run).onSlashCommandInteraction(event);

        verify(hook).sendMessage("Private or local network links are not allowed.");
        verify(replyAction).setAllowedMentions(List.of());
        verify(replyAction).queue();
    }

    @Test
    void ignoresOtherSlashCommands() {
        TldrService service = mock(TldrService.class);
        SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
        when(event.getName()).thenReturn("yen");

        new TldrCommand(service, Runnable::run).onSlashCommandInteraction(event);

        verify(event, never()).deferReply();
    }
}
