package com.dylansbogar.griddybot.utils;

import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.jsoup.select.Elements;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java YouTube transcript extractor using YouTube's public unauthenticated InnerTube player endpoint
 * (the same mechanism used by jdepoix/youtube-transcript-api).
 */
@Slf4j
final class YouTubeTranscriptExtractor {
    static final int MAX_TRANSCRIPT_CHARS = 45_000;

    private static final String ANDROID_CLIENT_VERSION = "20.10.38";
    private static final int ANDROID_SDK_VERSION = 33;
    private static final int MAX_YOUTUBE_REDIRECTS = 3;
    private static final String BROWSER_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final String ANDROID_USER_AGENT =
            "com.google.android.youtube/" + ANDROID_CLIENT_VERSION + " (Linux; U; Android 13) gzip";

    private static final Set<String> YOUTUBE_HOSTS = Set.of(
            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com"
    );
    private static final Set<String> SHORT_HOSTS = Set.of("youtu.be", "www.youtu.be");

    private static final Pattern VIDEO_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    private static final Pattern INNERTUBE_KEY_PATTERN =
            Pattern.compile("\"INNERTUBE_API_KEY\"\\s*:\\s*\"([A-Za-z0-9_-]{20,80})\"");

    private YouTubeTranscriptExtractor() {}

    static Optional<String> extractVideoId(URI uri) {
        if (uri == null || uri.getHost() == null) {
            return Optional.empty();
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.getPath() == null ? "" : uri.getPath();

        String candidate = null;
        if (SHORT_HOSTS.contains(host)) {
            candidate = firstPathSegment(path);
        } else if (YOUTUBE_HOSTS.contains(host)) {
            if (path.equals("/watch") || path.equals("/watch/")) {
                candidate = queryParam(uri.getRawQuery(), "v");
            } else if (path.startsWith("/shorts/") || path.startsWith("/live/") || path.startsWith("/embed/")) {
                String[] parts = path.split("/");
                if (parts.length >= 3) {
                    candidate = parts[2];
                }
            }
        }

        if (candidate != null && VIDEO_ID_PATTERN.matcher(candidate).matches()) {
            return Optional.of(candidate);
        }
        return Optional.empty();
    }

    static ContentExtractorService.ExtractedContent fetch(
            String videoId,
            ContentExtractorService.HttpFetcher httpFetcher,
            Consumer<URI> publicUriValidator) {
        if (videoId == null || !VIDEO_ID_PATTERN.matcher(videoId).matches()) {
            throw new IllegalArgumentException("That doesn't look like a valid YouTube video link.");
        }

        String watchUrl = "https://www.youtube.com/watch?v=" + videoId;
        try {
            // Step 1: Fetch watch page (following safe YouTube-only redirects) to obtain the public INNERTUBE_API_KEY.
            ContentExtractorService.FetchResponse watchResponse = getWithSafeYouTubeRedirects(
                    URI.create(watchUrl), "text/html", BROWSER_USER_AGENT, httpFetcher, publicUriValidator);
            if (watchResponse.statusCode() < 200 || watchResponse.statusCode() >= 300) {
                throw new IllegalArgumentException(
                        "Couldn't load that YouTube video (HTTP " + watchResponse.statusCode() + ").");
            }

            String apiKey = extractInnertubeApiKey(watchResponse.body())
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Couldn't read YouTube player metadata for that video."));

            // Step 2: Query unauthenticated InnerTube player endpoint with Android client context.
            URI playerUri = URI.create("https://www.youtube.com/youtubei/v1/player?key=" + apiKey);
            JSONObject requestBody = new JSONObject()
                    .put("context", new JSONObject()
                            .put("client", new JSONObject()
                                    .put("clientName", "ANDROID")
                                    .put("clientVersion", ANDROID_CLIENT_VERSION)
                                    .put("androidSdkVersion", ANDROID_SDK_VERSION)
                                    .put("hl", "en")
                                    .put("gl", "US")))
                    .put("videoId", videoId);

            ContentExtractorService.FetchResponse playerResponse =
                    httpFetcher.postJson(playerUri, requestBody.toString(), ANDROID_USER_AGENT);
            if (playerResponse.statusCode() < 200 || playerResponse.statusCode() >= 300) {
                throw new IllegalArgumentException(
                        "YouTube refused the transcript request (HTTP " + playerResponse.statusCode() + ").");
            }

            JSONObject playerJson = new JSONObject(playerResponse.body());
            validatePlayability(playerJson);

            JSONObject videoDetails = playerJson.optJSONObject("videoDetails");
            String title = videoDetails != null ? videoDetails.optString("title", "").trim() : "";
            if (title.isEmpty()) {
                title = "YouTube Video";
            }
            String author = videoDetails != null ? videoDetails.optString("author", "").trim() : "";
            long lengthSeconds = videoDetails != null ? parseLongSafe(videoDetails.optString("lengthSeconds", "0")) : 0;

            String captionUrl = selectCaptionTrackUrl(playerJson)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "That YouTube video doesn't have captions or a transcript available."));

            // Step 3: Strictly validate caption track URL and follow safe YouTube-only redirects.
            URI captionUri = validateCaptionTrackUri(captionUrl, publicUriValidator);
            ContentExtractorService.FetchResponse captionResponse = getWithSafeYouTubeRedirects(
                    captionUri, "application/xml,text/xml,*/*", ANDROID_USER_AGENT, httpFetcher, publicUriValidator);
            if (captionResponse.statusCode() < 200 || captionResponse.statusCode() >= 300) {
                throw new IllegalArgumentException(
                        "Couldn't download the YouTube transcript (HTTP " + captionResponse.statusCode() + ").");
            }

            // Step 4: Parse TimedText XML safely with Jsoup's XML parser (no XXE).
            String transcript = parseTranscriptXml(captionResponse.body());
            if (transcript.isBlank()) {
                throw new IllegalArgumentException("That YouTube video's transcript was empty.");
            }

            StringBuilder content = new StringBuilder();
            content.append("Video: ").append(title).append("\n");
            if (!author.isEmpty()) {
                content.append("Channel: ").append(author).append("\n");
            }
            if (lengthSeconds > 0) {
                content.append("Duration: ").append(formatDuration(lengthSeconds)).append("\n");
            }
            content.append("\nTranscript:\n").append(transcript);

            String thumbnailUrl = "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg";

            return new ContentExtractorService.ExtractedContent(
                    title,
                    ContentExtractorService.truncateContent(content.toString(), MAX_TRANSCRIPT_CHARS),
                    watchUrl,
                    thumbnailUrl,
                    ContentExtractorService.SourceKind.YOUTUBE
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("Interrupted while fetching YouTube transcript.");
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Failed to fetch YouTube transcript for video {}", videoId, e);
            throw new IllegalArgumentException("Couldn't fetch a transcript for that YouTube video.");
        }
    }

    private static ContentExtractorService.FetchResponse getWithSafeYouTubeRedirects(
            URI initialUri,
            String acceptHeader,
            String userAgent,
            ContentExtractorService.HttpFetcher httpFetcher,
            Consumer<URI> publicUriValidator) throws IOException, InterruptedException {
        URI current = initialUri;
        for (int hop = 0; hop <= MAX_YOUTUBE_REDIRECTS; hop++) {
            ContentExtractorService.FetchResponse response = httpFetcher.get(current, acceptHeader, userAgent);
            int status = response.statusCode();
            boolean redirect = status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
            if (redirect && response.location() != null && !response.location().isBlank()) {
                if (hop == MAX_YOUTUBE_REDIRECTS) {
                    throw new IllegalArgumentException("YouTube redirected too many times.");
                }
                URI resolved;
                try {
                    resolved = current.resolve(response.location().trim());
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("YouTube returned a malformed redirect.");
                }
                current = validateCaptionTrackUri(resolved.toASCIIString(), publicUriValidator);
                continue;
            }
            return response;
        }
        throw new IllegalArgumentException("YouTube redirected too many times.");
    }

    static Optional<String> extractInnertubeApiKey(String watchHtml) {
        if (watchHtml == null || watchHtml.isBlank()) {
            return Optional.empty();
        }
        Matcher matcher = INNERTUBE_KEY_PATTERN.matcher(watchHtml);
        return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    static Optional<String> selectCaptionTrackUrl(JSONObject playerJson) {
        JSONObject captions = playerJson.optJSONObject("captions");
        if (captions == null) {
            return Optional.empty();
        }
        JSONObject renderer = captions.optJSONObject("playerCaptionsTracklistRenderer");
        if (renderer == null) {
            return Optional.empty();
        }
        JSONArray tracks = renderer.optJSONArray("captionTracks");
        if (tracks == null || tracks.isEmpty()) {
            return Optional.empty();
        }

        String manualEnglish = null;
        String autoEnglish = null;
        String firstManual = null;
        String firstAny = null;

        for (int i = 0; i < tracks.length(); i++) {
            JSONObject track = tracks.optJSONObject(i);
            if (track == null) {
                continue;
            }
            String baseUrl = track.optString("baseUrl", "").trim();
            if (baseUrl.isEmpty()) {
                continue;
            }

            String lang = track.optString("languageCode", "").toLowerCase(Locale.ROOT);
            boolean isAuto = "asr".equalsIgnoreCase(track.optString("kind", ""));
            boolean isEnglish = lang.equals("en") || lang.startsWith("en-");

            if (firstAny == null) {
                firstAny = baseUrl;
            }
            if (!isAuto && firstManual == null) {
                firstManual = baseUrl;
            }
            if (isEnglish && !isAuto && manualEnglish == null) {
                manualEnglish = baseUrl;
            }
            if (isEnglish && isAuto && autoEnglish == null) {
                autoEnglish = baseUrl;
            }
        }

        if (manualEnglish != null) return Optional.of(manualEnglish);
        if (autoEnglish != null) return Optional.of(autoEnglish);
        if (firstManual != null) return Optional.of(firstManual);
        return Optional.ofNullable(firstAny);
    }

    static URI validateCaptionTrackUri(String rawUrl, Consumer<URI> publicUriValidator) {
        URI uri;
        try {
            uri = URI.create(rawUrl);
        } catch (Exception e) {
            throw new IllegalArgumentException("YouTube returned an invalid caption URL.");
        }

        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("YouTube caption URL must use HTTPS.");
        }

        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean allowedHost = host.equals("youtube.com")
                || host.endsWith(".youtube.com")
                || host.endsWith(".googlevideo.com");
        if (!allowedHost) {
            throw new IllegalArgumentException("Blocked unexpected YouTube caption host: " + host);
        }

        publicUriValidator.accept(uri);
        return uri;
    }

    static String parseTranscriptXml(String xml) {
        if (xml == null || xml.isBlank()) {
            return "";
        }

        Document doc = Jsoup.parse(xml, "", Parser.xmlParser());
        // Support both standard TimedText (<text>) and srv3 TimedText (<p><s>...</s></p>).
        Elements nodes = doc.select("text");
        if (nodes.isEmpty()) {
            nodes = doc.select("body > p");
        }
        if (nodes.isEmpty()) {
            nodes = doc.select("p");
        }

        StringBuilder sb = new StringBuilder();
        for (Element node : nodes) {
            String raw = Parser.unescapeEntities(node.text(), false);
            String cleaned = raw.replaceAll("\\s+", " ").trim();
            if (!cleaned.isEmpty()) {
                if (!sb.isEmpty()) {
                    sb.append(' ');
                }
                sb.append(cleaned);
            }
        }
        return sb.toString().trim();
    }

    private static void validatePlayability(JSONObject playerJson) {
        JSONObject playability = playerJson.optJSONObject("playabilityStatus");
        if (playability == null) {
            return;
        }
        String status = playability.optString("status", "OK");
        if (!"OK".equalsIgnoreCase(status)) {
            String reason = playability.optString("reason", "").trim();
            if (!reason.isEmpty()) {
                throw new IllegalArgumentException("YouTube video unavailable: " + reason);
            }
            throw new IllegalArgumentException("That YouTube video is private, age-restricted, or unavailable.");
        }
    }

    private static String firstPathSegment(String path) {
        for (String segment : path.split("/")) {
            if (!segment.isBlank()) {
                return segment;
            }
        }
        return null;
    }

    private static String queryParam(String rawQuery, String key) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return null;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                if (key.equals(k)) {
                    return URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                }
            }
        }
        return null;
    }

    private static long parseLongSafe(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    static String formatDuration(long totalSeconds) {
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        if (hours > 0) {
            return String.format("%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format("%d:%02d", minutes, seconds);
    }
}
