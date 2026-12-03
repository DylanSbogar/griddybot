package com.dylansbogar.griddybot.utils;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TldrServiceTest {

    @Test
    void summarizesFetchedUrlUsingConfiguredTldrModel() throws Exception {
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
                eq(TldrService.activeModel()),
                any(JSONObject.class)))
                .thenReturn("- Alice announced the servers are fixed.");

        TldrService.TldrResult result = service.summarize("https://x.com/alice/status/99");

        assertTrue(result.link());
        assertTrue(result.twitter());
        assertEquals("Tweet by Alice (@alice)", result.title());
        assertEquals("- Alice announced the servers are fixed.", result.summary());
        assertEquals("https://x.com/alice/status/99", result.sourceUrl());
        assertEquals("https://pbs.twimg.com/alice.jpg", result.thumbnailUrl());
        assertNull(result.query());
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
                eq(TldrService.activeModel()),
                any(JSONObject.class)))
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
    void guidesSystemPromptWhenOptionalQueryIsProvided() throws Exception {
        ContentExtractorService extractor = mock(ContentExtractorService.class);
        OpenRouterService openRouter = mock(OpenRouterService.class);
        TldrService service = new TldrService(extractor, openRouter);

        String review = "The printer is fast and affordable, but the bed leveling fails and the fan is loud.";
        when(extractor.extractUrl(review)).thenReturn(Optional.empty());
        when(openRouter.complete(
                contains("focus on the cons of this 3d printer review"),
                contains("fan is loud"),
                eq(TldrService.activeModel()),
                any(JSONObject.class)))
                .thenReturn("- Bed leveling frequently fails\n- Cooling fan is loud");

        TldrService.TldrResult result = service.summarize(review, "  focus on the cons of this 3d printer review  ");

        assertEquals("focus on the cons of this 3d printer review", result.query());
        assertTrue(result.summary().contains("Bed leveling"));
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
        when(openRouter.complete(
                eq(TldrService.SYSTEM_PROMPT),
                contains("some text"),
                eq(TldrService.activeModel()),
                any(JSONObject.class)))
                .thenThrow(new RuntimeException("OpenRouter error (HTTP 429): rate limited"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.summarize("some text"));
        assertTrue(ex.getMessage().contains("rate limited"));

        when(openRouter.complete(
                eq(TldrService.SYSTEM_PROMPT),
                contains("some text"),
                eq(TldrService.activeModel()),
                any(JSONObject.class)))
                .thenThrow(new RuntimeException("JSONException: unexpected <html><body>502</body></html>"));

        IllegalArgumentException genericEx = assertThrows(IllegalArgumentException.class, () -> service.summarize("some text"));
        assertFalse(genericEx.getMessage().contains("<html>"));
    }

    @Test
    void resolvesDefaultModelAndZdrProviderRoutingConfig() {
        assertEquals("deepseek/deepseek-v4.1-flash-1017", TldrService.resolveModel(null));
        assertEquals("deepseek/deepseek-v4.1-flash-1017", TldrService.resolveModel("   "));
        assertEquals("google/gemini-2.5-flash", TldrService.resolveModel("  google/gemini-2.5-flash  "));

        JSONObject config = TldrService.providerConfigForModel(ConversationService.SUMMARY_MODEL);
        assertNotNull(config);
        assertTrue(config.getBoolean("zdr"));
        assertEquals("deny", config.getString("data_collection"));
        assertEquals("price", config.getString("sort"));
        assertFalse(config.getBoolean("allow_fallbacks"));
        assertEquals(15, config.getJSONArray("only").length());
        assertEquals("sail-research/fp4/us", config.getJSONArray("only").getString(0));

        assertNull(TldrService.providerConfigForModel("google/gemini-2.5-flash"));
    }
}
