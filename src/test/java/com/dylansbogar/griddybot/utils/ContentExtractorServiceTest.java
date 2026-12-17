package com.dylansbogar.griddybot.utils;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContentExtractorServiceTest {
    private static final ContentExtractorService.HostResolver PUBLIC_DNS =
            host -> new InetAddress[]{InetAddress.getByName("93.184.216.34")};

    @Test
    void extractUrlInfersLinksAndLeavesPastedTextAlone() {
        ContentExtractorService service = new ContentExtractorService((uri, accept) -> null, PUBLIC_DNS);

        assertEquals(Optional.of("https://x.com/user/status/123456"),
                service.extractUrl("https://x.com/user/status/123456"));
        assertEquals(Optional.of("https://example.com/news/story"),
                service.extractUrl("  <https://example.com/news/story>  "));
        assertEquals(Optional.of("https://x.com/user/status/123456"),
                service.extractUrl("x.com/user/status/123456"));
        assertEquals(Optional.of("https://gtnhsucks.xyz/user/status/123456/en"),
                service.extractUrl("https://gtnhsucks.xyz/user/status/123456/en"));
        assertEquals(Optional.of("https://www.bbc.com/news/article"),
                service.extractUrl("www.bbc.com/news/article"));
        assertEquals(Optional.of("https://youtu.be/dQw4w9WgXcQ"),
                service.extractUrl("youtu.be/dQw4w9WgXcQ"));
        assertEquals(Optional.of("https://music.youtube.com/watch?v=dQw4w9WgXcQ"),
                service.extractUrl("music.youtube.com/watch?v=dQw4w9WgXcQ"));
        assertEquals(Optional.of("https://m.x.com/user/status/123456"),
                service.extractUrl("m.x.com/user/status/123456"));
        assertEquals(Optional.of("http://localhost:8080/admin"),
                service.extractUrl("http://localhost:8080/admin"));

        assertTrue(service.extractUrl("This is a long pasted rant about something.").isEmpty());
        assertTrue(service.extractUrl("Check this out https://example.com and summarize it").isEmpty());
        assertTrue(service.extractUrl("   ").isEmpty());
    }

    @Test
    void rejectsPrivateAndNonHttpUrls() {
        ContentExtractorService loopbackService = new ContentExtractorService(
                (uri, accept) -> null,
                host -> new InetAddress[]{InetAddress.getByName("127.0.0.1")}
        );
        ContentExtractorService lanService = new ContentExtractorService(
                (uri, accept) -> null,
                host -> new InetAddress[]{InetAddress.getByName("192.168.1.50")}
        );
        ContentExtractorService tailscaleService = new ContentExtractorService(
                (uri, accept) -> null,
                host -> new InetAddress[]{InetAddress.getByName("100.64.10.5")}
        );

        assertThrows(IllegalArgumentException.class, () -> loopbackService.fetchUrl("http://localhost:8080/secret"));
        assertThrows(IllegalArgumentException.class, () -> loopbackService.fetchUrl("https://evil.example/test"));
        assertThrows(IllegalArgumentException.class, () -> lanService.fetchUrl("https://router.example/admin"));
        assertThrows(IllegalArgumentException.class, () -> tailscaleService.fetchUrl("https://pi.example/status"));
        assertThrows(IllegalArgumentException.class, () -> loopbackService.fetchUrl("file:///etc/passwd"));
    }

    @Test
    void fetchesTwitterLinksViaFxTwitterIncludingGtnhsucksRewrite() {
        String fxJson = """
                {
                  "code": 200,
                  "tweet": {
                    "id": "189999999999",
                    "url": "https://x.com/devperson/status/189999999999",
                    "text": "We shipped a massive update that cuts memory usage in half.",
                    "author": {
                      "name": "Dev Person",
                      "screen_name": "devperson",
                      "avatar_url": "https://pbs.twimg.com/avatar.jpg"
                    },
                    "quote": {
                      "text": "Original bug report: this app eats 16GB RAM",
                      "author": {
                        "name": "User One",
                        "screen_name": "userone"
                      }
                    },
                    "media": {
                      "photos": [
                        { "altText": "Before and after memory benchmark chart" }
                      ]
                    }
                  }
                }
                """;

        Map<URI, ContentExtractorService.FetchResponse> responses = new HashMap<>();
        responses.put(URI.create("https://api.fxtwitter.com/devperson/status/189999999999"),
                new ContentExtractorService.FetchResponse(200, "application/json", null, fxJson));

        ContentExtractorService service = new ContentExtractorService(
                (uri, accept) -> responses.get(uri),
                PUBLIC_DNS
        );

        ContentExtractorService.ExtractedContent extracted =
                service.fetchUrl("https://gtnhsucks.xyz/devperson/status/189999999999/en?s=20");

        assertTrue(extracted.twitter());
        assertEquals("Tweet by Dev Person (@devperson)", extracted.title());
        assertEquals("https://x.com/devperson/status/189999999999", extracted.sourceUrl());
        assertEquals("https://pbs.twimg.com/avatar.jpg", extracted.thumbnailUrl());
        assertTrue(extracted.text().contains("cuts memory usage in half"));
        assertTrue(extracted.text().contains("Quoted tweet by User One (@userone)"));
        assertTrue(extracted.text().contains("Before and after memory benchmark chart"));
    }

    @Test
    void parsesTwitterArticlesFromFxTwitterJson() {
        String fxJson = """
                {
                  "code": 200,
                  "tweet": {
                    "id": "190000000001",
                    "url": "https://x.com/writer/status/190000000001",
                    "text": "",
                    "author": {
                      "name": "Long Writer",
                      "screen_name": "writer"
                    },
                    "article": {
                      "title": "Why Side Projects Stall",
                      "content": {
                        "blocks": [
                          { "text": "Paragraph one explains scope creep." },
                          { "text": "Paragraph two recommends shipping small." }
                        ]
                      }
                    }
                  }
                }
                """;

        ContentExtractorService.ExtractedContent extracted = ContentExtractorService
                .parseFxTwitterJson(fxJson, "https://x.com/writer/status/190000000001")
                .orElseThrow();

        assertEquals("Why Side Projects Stall", extracted.title());
        assertTrue(extracted.text().contains("Paragraph one explains scope creep."));
        assertTrue(extracted.text().contains("Paragraph two recommends shipping small."));
    }

    @Test
    void followsShortlinkRedirectIntoTwitterExtractor() {
        String fxJson = """
                {
                  "code": 200,
                  "tweet": {
                    "id": "42",
                    "url": "https://x.com/alice/status/42",
                    "text": "Shortlink destination tweet!",
                    "author": { "name": "Alice", "screen_name": "alice" }
                  }
                }
                """;

        Map<URI, ContentExtractorService.FetchResponse> responses = Map.of(
                URI.create("https://t.co/abc123"),
                new ContentExtractorService.FetchResponse(301, "", "https://x.com/alice/status/42", ""),
                URI.create("https://api.fxtwitter.com/alice/status/42"),
                new ContentExtractorService.FetchResponse(200, "application/json", null, fxJson)
        );

        ContentExtractorService service = new ContentExtractorService(
                (uri, accept) -> responses.get(uri),
                PUBLIC_DNS
        );

        ContentExtractorService.ExtractedContent extracted = service.fetchUrl("https://t.co/abc123");

        assertTrue(extracted.twitter());
        assertEquals("https://x.com/alice/status/42", extracted.sourceUrl());
        assertTrue(extracted.text().contains("Shortlink destination tweet!"));
    }

    @Test
    void extractsArticleHtmlAndStripsNavigationBoilerplate() {
        String html = """
                <html>
                  <head>
                    <title>Fallback Title</title>
                    <meta property="og:title" content="Big Tech Announcement" />
                    <meta property="og:image" content="https://example.com/hero.png" />
                  </head>
                  <body>
                    <nav>Home | About | Login | Subscribe</nav>
                    <article>
                      <h1>Big Tech Announcement</h1>
                      <p>Today the company announced a brand new open source compiler designed for speed and low memory usage across embedded systems.</p>
                      <p>Benchmarks show a 40 percent reduction in build times for medium repositories, with full compatibility for existing toolchains.</p>
                    </article>
                    <footer>Copyright 2026 Example Corp</footer>
                    <script>console.log("ignore me");</script>
                  </body>
                </html>
                """;

        ContentExtractorService service = new ContentExtractorService(
                (uri, accept) -> new ContentExtractorService.FetchResponse(200, "text/html; charset=utf-8", null, html),
                PUBLIC_DNS
        );

        ContentExtractorService.ExtractedContent extracted = service.fetchUrl("https://example.com/announcement");

        assertFalse(extracted.twitter());
        assertEquals("Big Tech Announcement", extracted.title());
        assertEquals("https://example.com/hero.png", extracted.thumbnailUrl());
        assertTrue(extracted.text().contains("40 percent reduction"));
        assertFalse(extracted.text().contains("Subscribe"));
        assertFalse(extracted.text().contains("ignore me"));
    }

    @Test
    void fallsBackToJinaReaderWhenDirectHtmlIsBlockedOrJsOnly() {
        String sparseHtml = "<html><head><title>App</title></head><body><div id='root'>Enable JS</div></body></html>";
        String jinaMarkdown = """
                Title: Real Rendered Article
                URL Source: https://spa.example.com/post

                Markdown Content:
                This article was rendered client-side and explains the full story in detail with lots of useful context.
                """;

        Map<URI, ContentExtractorService.FetchResponse> responses = Map.of(
                URI.create("https://spa.example.com/post"),
                new ContentExtractorService.FetchResponse(200, "text/html", null, sparseHtml),
                URI.create("https://r.jina.ai/https://spa.example.com/post"),
                new ContentExtractorService.FetchResponse(200, "text/plain", null, jinaMarkdown)
        );

        ContentExtractorService service = new ContentExtractorService(
                (uri, accept) -> responses.get(uri),
                PUBLIC_DNS
        );

        ContentExtractorService.ExtractedContent extracted = service.fetchUrl("https://spa.example.com/post");

        assertEquals("Real Rendered Article", extracted.title());
        assertTrue(extracted.text().contains("rendered client-side"));
        assertEquals("https://spa.example.com/post", extracted.sourceUrl());
    }

    @Test
    void preservesArticleBlocksWhenArticleIsNestedInsideListItem() {
        String html = """
                <html>
                  <head>
                    <meta property="og:title" content="Feed Post" />
                    <meta property="og:image" content="https://example.com/has space.png" />
                  </head>
                  <body>
                    <ul>
                      <li>
                        <article>
                          <p>First paragraph of the feed item with plenty of meaningful details to summarize cleanly.</p>
                          <p>Second paragraph of the feed item adding even more context and conclusions for the reader.</p>
                        </article>
                      </li>
                    </ul>
                  </body>
                </html>
                """;

        ContentExtractorService.ExtractedContent extracted = ContentExtractorService.extractFromHtml(
                html, "https://example.com/feed", ContentExtractorService.SourceKind.WEB);

        assertEquals("Feed Post", extracted.title());
        assertEquals(null, extracted.thumbnailUrl());
        assertTrue(extracted.text().contains("First paragraph"));
        assertTrue(extracted.text().contains("\nSecond paragraph"));
    }

    @Test
    void malformedRedirectLocationFallsBackToJinaReader() {
        String jinaMarkdown = """
                Title: Recovered Page
                URL Source: https://example.com/broken-redirect

                Markdown Content:
                Recovered content via Jina Reader despite a broken redirect header.
                """;

        Map<URI, ContentExtractorService.FetchResponse> responses = Map.of(
                URI.create("https://example.com/broken-redirect"),
                new ContentExtractorService.FetchResponse(302, "", "https://example.com/bad path with spaces", ""),
                URI.create("https://r.jina.ai/https://example.com/broken-redirect"),
                new ContentExtractorService.FetchResponse(200, "text/plain", null, jinaMarkdown)
        );

        ContentExtractorService service = new ContentExtractorService(
                (uri, accept) -> responses.get(uri),
                PUBLIC_DNS
        );

        ContentExtractorService.ExtractedContent extracted = service.fetchUrl("https://example.com/broken-redirect");

        assertEquals("Recovered Page", extracted.title());
        assertTrue(extracted.text().contains("Recovered content via Jina Reader"));
    }

    @Test
    void rejectsBinaryContentTypesWithoutFallingBack() {
        ContentExtractorService service = new ContentExtractorService(
                (uri, accept) -> new ContentExtractorService.FetchResponse(200, "image/png", null, ""),
                PUBLIC_DNS
        );

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.fetchUrl("https://example.com/picture.png"));
        assertTrue(ex.getMessage().toLowerCase().contains("binary"));
    }
}
