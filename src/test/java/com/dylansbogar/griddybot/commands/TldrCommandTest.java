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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
        }).when(deferral).queue(any(Consumer.class), any(Consumer.class));

        when(service.summarize("https://x.com/alice/status/123", null))
                .thenReturn(new TldrService.TldrResult(
                        "Tweet by Alice (@alice)",
                        "- Point one\n- Point two",
                        "https://x.com/alice/status/123",
                        "https://pbs.twimg.com/avatar.jpg",
                        ContentExtractorService.SourceKind.TWITTER,
                        true,
                        null
                ));
        when(hook.sendMessageEmbeds(any(MessageEmbed.class))).thenReturn(replyAction);

        new TldrCommand(service, Runnable::run).onSlashCommandInteraction(event);

        ArgumentCaptor<MessageEmbed> captor = ArgumentCaptor.forClass(MessageEmbed.class);
        verify(hook).sendMessageEmbeds(captor.capture());
        verify(replyAction).queue(isNull(), any(Consumer.class));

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
    @SuppressWarnings("unchecked")
    void forwardsOptionalQueryAndShowsItInEmbed() {
        TldrService service = mock(TldrService.class);
        SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
        User user = mock(User.class);
        OptionMapping content = mock(OptionMapping.class);
        OptionMapping query = mock(OptionMapping.class);
        ReplyCallbackAction deferral = mock(ReplyCallbackAction.class);
        InteractionHook hook = mock(InteractionHook.class);
        WebhookMessageCreateAction<Message> replyAction = mock(WebhookMessageCreateAction.class);

        when(event.getName()).thenReturn("tldr");
        when(event.getUser()).thenReturn(user);
        when(user.getEffectiveName()).thenReturn("Dylan");
        when(event.getOption("content")).thenReturn(content);
        when(event.getOption("query")).thenReturn(query);
        when(content.getAsString()).thenReturn("https://youtu.be/dQw4w9WgXcQ");
        when(query.getAsString()).thenReturn("give it to me in a sentence");
        when(event.deferReply()).thenReturn(deferral);
        doAnswer(invocation -> {
            Consumer<InteractionHook> callback = invocation.getArgument(0);
            callback.accept(hook);
            return null;
        }).when(deferral).queue(any(Consumer.class), any(Consumer.class));

        when(service.summarize("https://youtu.be/dQw4w9WgXcQ", "give it to me in a sentence"))
                .thenReturn(new TldrService.TldrResult(
                        "3D Printer Review",
                        "It prints fast but the noisy fan and flaky bed leveling hold it back.",
                        "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                        "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                        ContentExtractorService.SourceKind.YOUTUBE,
                        true,
                        "give it to me in a sentence"
                ));
        when(hook.sendMessageEmbeds(any(MessageEmbed.class))).thenReturn(replyAction);

        new TldrCommand(service, Runnable::run).onSlashCommandInteraction(event);

        ArgumentCaptor<MessageEmbed> captor = ArgumentCaptor.forClass(MessageEmbed.class);
        verify(hook).sendMessageEmbeds(captor.capture());

        MessageEmbed embed = captor.getValue();
        assertEquals(
                "> *give it to me in a sentence*\n\nIt prints fast but the noisy fan and flaky bed leveling hold it back.",
                embed.getDescription()
        );
    }

    @Test
    void buildsPastedTextEmbedWithoutSourceUrl() {
        MessageEmbed embed = TldrCommand.buildEmbed(
                new TldrService.TldrResult("TL;DR", "- Summary bullet", null, null,
                        ContentExtractorService.SourceKind.WEB, false, null),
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
                        true,
                        null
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
    void dropsMalformedThumbnailAndSourceUrlsWithoutCrashingEmbed() {
        MessageEmbed embed = TldrCommand.buildEmbed(
                new TldrService.TldrResult(
                        "Article With Bad Meta",
                        "- Still summarizes cleanly",
                        "https://example.com/bad url",
                        "https://example.com/my image.png",
                        ContentExtractorService.SourceKind.WEB,
                        true,
                        null
                ),
                "Dylan"
        );

        assertEquals("Article With Bad Meta", embed.getTitle());
        assertNull(embed.getUrl());
        assertNull(embed.getThumbnail());
        assertEquals("- Still summarizes cleanly", embed.getDescription());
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
        }).when(deferral).queue(any(Consumer.class), any(Consumer.class));

        when(service.summarize("http://localhost/admin", null))
                .thenThrow(new IllegalArgumentException("Private or local network links are not allowed."));
        when(hook.sendMessage("Private or local network links are not allowed.")).thenReturn(replyAction);
        when(replyAction.setAllowedMentions(anyList())).thenReturn(replyAction);

        new TldrCommand(service, Runnable::run).onSlashCommandInteraction(event);

        verify(hook).sendMessage("Private or local network links are not allowed.");
        verify(replyAction).setAllowedMentions(List.of());
        verify(replyAction).queue(isNull(), any(Consumer.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void guardsAgainstNullAndOverlongErrorMessages() {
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
        when(content.getAsString()).thenReturn("broken");
        when(event.deferReply()).thenReturn(deferral);
        doAnswer(invocation -> {
            Consumer<InteractionHook> callback = invocation.getArgument(0);
            callback.accept(hook);
            return null;
        }).when(deferral).queue(any(Consumer.class), any(Consumer.class));
        when(hook.sendMessage(anyString())).thenReturn(replyAction);
        when(replyAction.setAllowedMentions(anyList())).thenReturn(replyAction);

        doThrow(new IllegalArgumentException((String) null)).when(service).summarize("broken", null);
        new TldrCommand(service, Runnable::run).onSlashCommandInteraction(event);

        doThrow(new IllegalArgumentException("e".repeat(2500))).when(service).summarize("broken", null);
        new TldrCommand(service, Runnable::run).onSlashCommandInteraction(event);

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(hook, times(2)).sendMessage(captor.capture());
        List<String> sent = captor.getAllValues();
        assertEquals("Something went wrong while summarizing that.", sent.get(0));
        assertTrue(sent.get(1).length() <= Message.MAX_CONTENT_LENGTH);
        assertTrue(sent.get(1).endsWith("…"));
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
