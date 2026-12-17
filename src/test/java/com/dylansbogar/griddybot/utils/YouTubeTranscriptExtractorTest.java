package com.dylansbogar.griddybot.utils;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.URI;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YouTubeTranscriptExtractorTest {
    private static final ContentExtractorService.HostResolver PUBLIC_DNS =
            host -> new InetAddress[]{InetAddress.getByName("142.250.70.206")};

    @Test
    void extractsVideoIdsFromSupportedYouTubeUrls() {
        assertEquals(Optional.of("dQw4w9WgXcQ"),
                YouTubeTranscriptExtractor.extractVideoId(URI.create("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=30s")));
        assertEquals(Optional.of("dQw4w9WgXcQ"),
                YouTubeTranscriptExtractor.extractVideoId(URI.create("https://youtu.be/dQw4w9WgXcQ?si=abc")));
        assertEquals(Optional.of("dQw4w9WgXcQ"),
                YouTubeTranscriptExtractor.extractVideoId(URI.create("https://www.youtube.com/shorts/dQw4w9WgXcQ")));
        assertEquals(Optional.of("dQw4w9WgXcQ"),
                YouTubeTranscriptExtractor.extractVideoId(URI.create("https://m.youtube.com/live/dQw4w9WgXcQ")));
        assertEquals(Optional.of("dQw4w9WgXcQ"),
                YouTubeTranscriptExtractor.extractVideoId(URI.create("https://music.youtube.com/watch?v=dQw4w9WgXcQ")));

        assertTrue(YouTubeTranscriptExtractor.extractVideoId(URI.create("https://www.youtube.com/watch?v=short")).isEmpty());
        assertTrue(YouTubeTranscriptExtractor.extractVideoId(URI.create("https://www.youtube.com/@channel")).isEmpty());
        assertTrue(YouTubeTranscriptExtractor.extractVideoId(URI.create("https://example.com/watch?v=dQw4w9WgXcQ")).isEmpty());
    }

    @Test
    void fetchesTranscriptViaInnerTubeAndPrefersManualEnglishCaptions() {
        String apiKey = "AIzaSyA1234567890abcdefghijkLMNOPQRST";
        String watchHtml = "<html><script>ytcfg.set({\"INNERTUBE_API_KEY\":\"" + apiKey + "\"});</script></html>";
        String playerJson = """
                {
                  "playabilityStatus": { "status": "OK" },
                  "videoDetails": {
                    "title": "Why Trains Are Great",
                    "author": "Rail Fan",
                    "lengthSeconds": "754"
                  },
                  "captions": {
                    "playerCaptionsTracklistRenderer": {
                      "captionTracks": [
                        {
                          "baseUrl": "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=en&kind=asr",
                          "languageCode": "en",
                          "kind": "asr"
                        },
                        {
                          "baseUrl": "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=en",
                          "languageCode": "en"
                        }
                      ]
                    }
                  }
                }
                """;
        String timedTextXml = """
                <?xml version="1.0" encoding="utf-8" ?>
                <transcript>
                  <text start="0.0" dur="3.0">Welcome back! Today we&#39;re looking at high-speed rail.</text>
                  <text start="3.0" dur="4.0">Electric trains beat highways on energy efficiency.</text>
                </transcript>
                """;

        ContentExtractorService.HttpFetcher fetcher = new ContentExtractorService.HttpFetcher() {
            @Override
            public ContentExtractorService.FetchResponse get(URI uri, String acceptHeader) {
                if (uri.toASCIIString().equals("https://www.youtube.com/watch?v=dQw4w9WgXcQ")) {
                    return new ContentExtractorService.FetchResponse(200, "text/html", null, watchHtml);
                }
                if (uri.toASCIIString().equals("https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=en")) {
                    return new ContentExtractorService.FetchResponse(200, "application/xml", null, timedTextXml);
                }
                throw new AssertionError("Unexpected GET: " + uri);
            }

            @Override
            public ContentExtractorService.FetchResponse postJson(URI uri, String jsonBody) {
                assertEquals("https://www.youtube.com/youtubei/v1/player?key=" + apiKey, uri.toASCIIString());
                assertTrue(jsonBody.contains("\"clientName\":\"ANDROID\""));
                assertTrue(jsonBody.contains("\"videoId\":\"dQw4w9WgXcQ\""));
                return new ContentExtractorService.FetchResponse(200, "application/json", null, playerJson);
            }
        };

        ContentExtractorService service = new ContentExtractorService(fetcher, PUBLIC_DNS);
        ContentExtractorService.ExtractedContent extracted = service.fetchUrl("https://youtu.be/dQw4w9WgXcQ?t=12");

        assertTrue(extracted.youtube());
        assertFalse(extracted.twitter());
        assertEquals("Why Trains Are Great", extracted.title());
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", extracted.sourceUrl());
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", extracted.thumbnailUrl());
        assertTrue(extracted.text().contains("Channel: Rail Fan"));
        assertTrue(extracted.text().contains("Duration: 12:34"));
        assertTrue(extracted.text().contains("Welcome back! Today we're looking at high-speed rail."));
        assertTrue(extracted.text().contains("Electric trains beat highways on energy efficiency."));
    }

    @Test
    void parsesSrv3XmlAndIgnoresXxeDeclarations() {
        String srv3Xml = """
                <?xml version="1.0" encoding="utf-8"?>
                <!DOCTYPE timedtext [<!ENTITY secret SYSTEM "file:///etc/passwd">]>
                <timedtext format="3">
                  <body>
                    <p t="0" d="2000"><s>First </s><s>sentence &amp;#39;here&amp;#39;.</s></p>
                    <p t="2000" d="2000"><s>Second sentence &secret;</s></p>
                  </body>
                </timedtext>
                """;

        String transcript = YouTubeTranscriptExtractor.parseTranscriptXml(srv3Xml);

        assertTrue(transcript.contains("First sentence 'here'."));
        assertTrue(transcript.contains("Second sentence"));
        assertFalse(transcript.contains("root:"));
    }

    @Test
    void blocksUnexpectedCaptionHostAndNonHttpsCaptionUrls() {
        assertThrows(IllegalArgumentException.class, () ->
                YouTubeTranscriptExtractor.validateCaptionTrackUri("https://evil.example.com/captions", uri -> {}));
        assertThrows(IllegalArgumentException.class, () ->
                YouTubeTranscriptExtractor.validateCaptionTrackUri("http://www.youtube.com/api/timedtext", uri -> {}));
        assertThrows(IllegalArgumentException.class, () ->
                YouTubeTranscriptExtractor.validateCaptionTrackUri("https://youtube.com.evil.com/api/timedtext", uri -> {}));
    }

    @Test
    void surfacesCleanErrorWhenVideoHasNoCaptions() {
        String apiKey = "AIzaSyA1234567890abcdefghijkLMNOPQRST";
        String watchHtml = "{\"INNERTUBE_API_KEY\":\"" + apiKey + "\"}";
        String playerJson = """
                {
                  "playabilityStatus": { "status": "OK" },
                  "videoDetails": { "title": "Instrumental Track", "author": "Artist" }
                }
                """;

        ContentExtractorService.HttpFetcher fetcher = new ContentExtractorService.HttpFetcher() {
            @Override
            public ContentExtractorService.FetchResponse get(URI uri, String acceptHeader) {
                return new ContentExtractorService.FetchResponse(200, "text/html", null, watchHtml);
            }

            @Override
            public ContentExtractorService.FetchResponse postJson(URI uri, String jsonBody) {
                return new ContentExtractorService.FetchResponse(200, "application/json", null, playerJson);
            }
        };

        ContentExtractorService service = new ContentExtractorService(fetcher, PUBLIC_DNS);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.fetchUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"));
        assertTrue(ex.getMessage().toLowerCase().contains("captions"));
    }

    @Test
    void followsShortlinkRedirectIntoYouTubeExtractor() {
        String apiKey = "AIzaSyA1234567890abcdefghijkLMNOPQRST";
        String watchHtml = "{\"INNERTUBE_API_KEY\":\"" + apiKey + "\"}";
        String playerJson = """
                {
                  "playabilityStatus": { "status": "OK" },
                  "videoDetails": { "title": "Redirected Video", "author": "Creator" },
                  "captions": {
                    "playerCaptionsTracklistRenderer": {
                      "captionTracks": [
                        { "baseUrl": "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=en", "languageCode": "en" }
                      ]
                    }
                  }
                }
                """;
        String xml = "<transcript><text start=\"0\">Hello from redirected video</text></transcript>";

        Map<String, ContentExtractorService.FetchResponse> gets = Map.of(
                "https://t.co/yt123", new ContentExtractorService.FetchResponse(301, "", "https://youtu.be/dQw4w9WgXcQ", ""),
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ", new ContentExtractorService.FetchResponse(200, "text/html", null, watchHtml),
                "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=en", new ContentExtractorService.FetchResponse(200, "application/xml", null, xml)
        );

        ContentExtractorService.HttpFetcher fetcher = new ContentExtractorService.HttpFetcher() {
            @Override
            public ContentExtractorService.FetchResponse get(URI uri, String acceptHeader) {
                return gets.get(uri.toASCIIString());
            }

            @Override
            public ContentExtractorService.FetchResponse postJson(URI uri, String jsonBody) {
                return new ContentExtractorService.FetchResponse(200, "application/json", null, playerJson);
            }
        };

        ContentExtractorService service = new ContentExtractorService(fetcher, PUBLIC_DNS);
        ContentExtractorService.ExtractedContent extracted = service.fetchUrl("https://t.co/yt123");

        assertTrue(extracted.youtube());
        assertEquals("Redirected Video", extracted.title());
        assertTrue(extracted.text().contains("Hello from redirected video"));
    }

    @Test
    void followsSafeYouTubeCaptionRedirectAndBlocksExternalRedirect() {
        String apiKey = "AIzaSyA1234567890abcdefghijkLMNOPQRST";
        String watchHtml = "{\"INNERTUBE_API_KEY\":\"" + apiKey + "\"}";
        String playerJson = """
                {
                  "playabilityStatus": { "status": "OK" },
                  "videoDetails": { "title": "CDN Redirect Video", "author": "Creator" },
                  "captions": {
                    "playerCaptionsTracklistRenderer": {
                      "captionTracks": [
                        { "baseUrl": "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=en", "languageCode": "en" }
                      ]
                    }
                  }
                }
                """;
        String xml = "<transcript><text start=\"0\">Transcript after CDN redirect</text></transcript>";

        Map<String, ContentExtractorService.FetchResponse> safeGets = Map.of(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                new ContentExtractorService.FetchResponse(200, "text/html", null, watchHtml),
                "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=en",
                new ContentExtractorService.FetchResponse(302, "", "https://rr1.googlevideo.com/timedtext?id=1", ""),
                "https://rr1.googlevideo.com/timedtext?id=1",
                new ContentExtractorService.FetchResponse(200, "application/xml", null, xml)
        );

        ContentExtractorService safeService = new ContentExtractorService(new ContentExtractorService.HttpFetcher() {
            @Override
            public ContentExtractorService.FetchResponse get(URI uri, String acceptHeader) {
                return safeGets.get(uri.toASCIIString());
            }

            @Override
            public ContentExtractorService.FetchResponse postJson(URI uri, String jsonBody) {
                return new ContentExtractorService.FetchResponse(200, "application/json", null, playerJson);
            }
        }, PUBLIC_DNS);

        ContentExtractorService.ExtractedContent extracted =
                safeService.fetchUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        assertTrue(extracted.text().contains("Transcript after CDN redirect"));

        Map<String, ContentExtractorService.FetchResponse> evilGets = Map.of(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                new ContentExtractorService.FetchResponse(200, "text/html", null, watchHtml),
                "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=en",
                new ContentExtractorService.FetchResponse(302, "", "https://evil.example.com/captions", "")
        );

        ContentExtractorService evilService = new ContentExtractorService(new ContentExtractorService.HttpFetcher() {
            @Override
            public ContentExtractorService.FetchResponse get(URI uri, String acceptHeader) {
                return evilGets.get(uri.toASCIIString());
            }

            @Override
            public ContentExtractorService.FetchResponse postJson(URI uri, String jsonBody) {
                return new ContentExtractorService.FetchResponse(200, "application/json", null, playerJson);
            }
        }, PUBLIC_DNS);

        assertThrows(IllegalArgumentException.class,
                () -> evilService.fetchUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"));
    }
}
