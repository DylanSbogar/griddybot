package com.dylansbogar.griddybot.utils;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TldrServiceTest {

    @Test
    void summarizesFetchedUrlUsingConversationSummaryModel() throws Exception {
        ContentExtractorService extractor = mock(ContentExtractorService.class);
        OpenRouterService openRouter = mock(OpenRouterService.class);
        TldrService service = new TldrService(extractor, openRouter);

        when(extractor.extractUrl("https://x.com/alice/status/99"))
                .thenReturn(Optional.of("https://x.com/alice/status/99"));
        when(extractor.fetchUrl("https://x.com/alice/status/99"))
                .thenReturn(new ContentExtractorService.ExtractedContent(
                        "Tweet by Alice (@alice)",
                        "Big news: servers are finally fixed.",
                        "https://x.com/alice/status/99",
                        "https://pbs.twimg.com/alice.jpg",
                        ContentExtractorService.SourceKind.TWITTER
                ));
        when(openRouter.complete(
                eq(TldrService.SYSTEM_PROMPT),
                contains("Big news: servers are finally fixed."),
                eq(ConversationService.SUMMARY_MODEL)))
                .thenReturn("- Alice announced the servers are fixed.");

        TldrService.TldrResult result = service.summarize("https://x.com/alice/status/99");

        assertTrue(result.link());
        assertTrue(result.twitter());
        assertEquals("Tweet by Alice (@alice)", result.title());
        assertEquals("- Alice announced the servers are fixed.", result.summary());
        assertEquals("https://x.com/alice/status/99", result.sourceUrl());
        assertEquals("https://pbs.twimg.com/alice.jpg", result.thumbnailUrl());
    }

    @Test
    void summarizesPastedTextDirectlyWithoutFetching() throws Exception {
        ContentExtractorService extractor = mock(ContentExtractorService.class);
        OpenRouterService openRouter = mock(OpenRouterService.class);
        TldrService service = new TldrService(extractor, openRouter);

        String pastedText = "Long essay about why tabs beat spaces in every conceivable universe.";
        when(extractor.extractUrl(pastedText)).thenReturn(Optional.empty());
        when(openRouter.complete(
                eq(TldrService.SYSTEM_PROMPT),
                contains("tabs beat spaces"),
                eq(ConversationService.SUMMARY_MODEL)))
                .thenReturn("- Author strongly prefers tabs over spaces.");

        TldrService.TldrResult result = service.summarize(pastedText);

        verify(extractor, never()).fetchUrl(pastedText);
        assertFalse(result.link());
        assertFalse(result.twitter());
        assertEquals("TL;DR", result.title());
        assertNull(result.sourceUrl());
        assertEquals("- Author strongly prefers tabs over spaces.", result.summary());
    }

    @Test
    void rejectsBlankInput() {
        TldrService service = new TldrService(mock(ContentExtractorService.class), mock(OpenRouterService.class));
        assertThrows(IllegalArgumentException.class, () -> service.summarize("   "));
    }

    @Test
    void wrapsOpenRouterFailureInCleanError() throws Exception {
        ContentExtractorService extractor = mock(ContentExtractorService.class);
        OpenRouterService openRouter = mock(OpenRouterService.class);
        TldrService service = new TldrService(extractor, openRouter);

        when(extractor.extractUrl("some text")).thenReturn(Optional.empty());
        when(openRouter.complete(eq(TldrService.SYSTEM_PROMPT), contains("some text"), eq(TldrService.activeModel())))
                .thenThrow(new RuntimeException("OpenRouter error (HTTP 429): rate limited"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.summarize("some text"));
        assertTrue(ex.getMessage().contains("rate limited"));

        when(openRouter.complete(eq(TldrService.SYSTEM_PROMPT), contains("some text"), eq(TldrService.activeModel())))
                .thenThrow(new RuntimeException("JSONException: unexpected <html><body>502</body></html>"));

        IllegalArgumentException genericEx = assertThrows(IllegalArgumentException.class, () -> service.summarize("some text"));
        assertFalse(genericEx.getMessage().contains("<html>"));
    }

    @Test
    void resolvesDefaultAndCustomTldrModel() {
        assertEquals(ConversationService.SUMMARY_MODEL, TldrService.resolveModel(null));
        assertEquals(ConversationService.SUMMARY_MODEL, TldrService.resolveModel("   "));
        assertEquals("google/gemini-2.5-flash", TldrService.resolveModel("  google/gemini-2.5-flash  "));
    }
}
