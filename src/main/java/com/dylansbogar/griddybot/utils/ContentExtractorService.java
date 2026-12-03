package com.dylansbogar.griddybot.utils;

import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
public class ContentExtractorService {
    static final int MAX_CONTENT_CHARS = 12_000;
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final int MIN_HTML_TEXT_CHARS = 200;
    private static final int MAX_REDIRECTS = 5;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(12);
    private static final String USER_AGENT =
            "Mozilla/5.0 (compatible; Griddybot/1.0; +https://github.com/DylanSbogar/griddybot)";

    private static final Pattern BARE_URL_PATTERN = Pattern.compile(
            "^(?:www\\.|(?:mobile\\.|m\\.)?(?:x\\.com|twitter\\.com|fxtwitter\\.com|vxtwitter\\.com|fixupx\\.com|gtnhsucks\\.xyz)/|(?:m\\.|music\\.)?youtube\\.com/|youtu\\.be/)\\S+$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern TWITTER_STATUS_PATTERN = Pattern.compile(
            "^https?://(?:www\\.|mobile\\.|m\\.)?(?:x\\.com|twitter\\.com|fxtwitter\\.com|vxtwitter\\.com|fixupx\\.com|gtnhsucks\\.xyz)/(?:i/web|([A-Za-z0-9_]{1,32}))/status/(\\d+)(?:/[A-Za-z]{2})?(?:[/?#].*)?$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Set<String> TWITTER_HOSTS = Set.of(
            "x.com", "www.x.com", "mobile.x.com", "m.x.com",
            "twitter.com", "www.twitter.com", "mobile.twitter.com", "m.twitter.com",
            "fxtwitter.com", "www.fxtwitter.com",
            "vxtwitter.com", "www.vxtwitter.com",
            "fixupx.com", "www.fixupx.com",
            "gtnhsucks.xyz", "www.gtnhsucks.xyz"
    );

    private final HttpFetcher httpFetcher;
    private final HostResolver hostResolver;

    public enum SourceKind {
        WEB, TWITTER, YOUTUBE
    }

    public record ExtractedContent(
            String title,
            String text,
            String sourceUrl,
            String thumbnailUrl,
            SourceKind sourceKind
    ) {
        public boolean twitter() {
            return sourceKind == SourceKind.TWITTER;
        }

        public boolean youtube() {
            return sourceKind == SourceKind.YOUTUBE;
        }
    }

    public record FetchResponse(int statusCode, String contentType, String location, String body) {}

    @FunctionalInterface
    interface HttpFetcher {
        FetchResponse get(URI uri, String acceptHeader) throws IOException, InterruptedException;

        default FetchResponse get(URI uri, String acceptHeader, String userAgent)
                throws IOException, InterruptedException {
            return get(uri, acceptHeader);
        }

        default FetchResponse postJson(URI uri, String jsonBody) throws IOException, InterruptedException {
            throw new UnsupportedOperationException("POST not supported by this test fetcher");
        }

        default FetchResponse postJson(URI uri, String jsonBody, String userAgent)
                throws IOException, InterruptedException {
            return postJson(uri, jsonBody);
        }
    }

    @FunctionalInterface
    interface HostResolver {
        InetAddress[] resolve(String host) throws IOException;
    }

    public ContentExtractorService() {
        this(defaultFetcher(), InetAddress::getAllByName);
    }

    ContentExtractorService(HttpFetcher httpFetcher, HostResolver hostResolver) {
        this.httpFetcher = httpFetcher;
        this.hostResolver = hostResolver;
    }

    private static HttpFetcher defaultFetcher() {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(REQUEST_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        return new HttpFetcher() {
            @Override
            public FetchResponse get(URI uri, String acceptHeader) throws IOException, InterruptedException {
                return get(uri, acceptHeader, USER_AGENT);
            }

            @Override
            public FetchResponse get(URI uri, String acceptHeader, String userAgent)
                    throws IOException, InterruptedException {
                HttpRequest.Builder builder = HttpRequest.newBuilder()
                        .uri(uri)
                        .timeout(REQUEST_TIMEOUT)
                        .header("User-Agent", (userAgent == null || userAgent.isBlank()) ? USER_AGENT : userAgent)
                        .GET();
                if (acceptHeader != null && !acceptHeader.isBlank()) {
                    builder.header("Accept", acceptHeader);
                }
                return send(client, builder.build());
            }

            @Override
            public FetchResponse postJson(URI uri, String jsonBody) throws IOException, InterruptedException {
                return postJson(uri, jsonBody, USER_AGENT);
            }

            @Override
            public FetchResponse postJson(URI uri, String jsonBody, String userAgent)
                    throws IOException, InterruptedException {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(uri)
                        .timeout(REQUEST_TIMEOUT)
                        .header("User-Agent", (userAgent == null || userAgent.isBlank()) ? USER_AGENT : userAgent)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                        .build();
                return send(client, request);
            }
        };
    }

    private static FetchResponse send(HttpClient client, HttpRequest request) throws IOException, InterruptedException {
        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        String contentType = response.headers().firstValue("content-type").orElse("");
        String location = response.headers().firstValue("location").orElse(null);
        if (isBinaryContentType(contentType)) {
            response.body().close();
            return new FetchResponse(response.statusCode(), contentType, location, "");
        }
        String body = readLimitedBody(response.body());
        return new FetchResponse(response.statusCode(), contentType, location, body);
    }

    static boolean isBinaryContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return false;
        }
        String lower = contentType.toLowerCase(Locale.ROOT);
        return lower.startsWith("image/")
                || lower.startsWith("video/")
                || lower.startsWith("audio/")
                || lower.startsWith("font/")
                || lower.startsWith("application/pdf")
                || lower.startsWith("application/octet-stream")
                || lower.startsWith("application/zip");
    }

    private static String readLimitedBody(InputStream stream) throws IOException {
        try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                int toWrite = Math.min(read, MAX_BODY_BYTES - total);
                out.write(buffer, 0, toWrite);
                total += toWrite;
                if (total >= MAX_BODY_BYTES) {
                    break;
                }
            }
            return out.toString(StandardCharsets.UTF_8);
        }
    }

    /**
     * Infers whether the user's input is a single URL and returns the normalized URL if so.
     * Supports Discord suppressed links like {@code <https://example.com>} and bare common links like {@code x.com/...}.
     */
    public Optional<String> extractUrl(String rawInput) {
        if (rawInput == null) {
            return Optional.empty();
        }
        String trimmed = rawInput.trim();
        if (trimmed.isEmpty()) {
            return Optional.empty();
        }
        if (trimmed.startsWith("<") && trimmed.endsWith(">") && trimmed.length() > 2) {
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        if (trimmed.chars().anyMatch(Character::isWhitespace)) {
            return Optional.empty();
        }

        String candidate;
        boolean explicitScheme = trimmed.regionMatches(true, 0, "http://", 0, 7)
                || trimmed.regionMatches(true, 0, "https://", 0, 8);
        if (explicitScheme) {
            candidate = trimmed;
        } else if (BARE_URL_PATTERN.matcher(trimmed).matches()) {
            candidate = "https://" + trimmed;
        } else {
            return Optional.empty();
        }

        try {
            URI uri = new URI(candidate);
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                return Optional.empty();
            }
            if (!explicitScheme && !uri.getHost().contains(".")) {
                return Optional.empty();
            }
            return Optional.of(uri.toASCIIString());
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }

    public ExtractedContent fetchUrl(String url) {
        URI initialUri = parseAndValidatePublicUri(url);

        if (TWITTER_STATUS_PATTERN.matcher(initialUri.toASCIIString()).matches()) {
            return fetchTwitter(initialUri.toASCIIString());
        }

        Optional<String> youtubeId = YouTubeTranscriptExtractor.extractVideoId(initialUri);
        if (youtubeId.isPresent()) {
            return YouTubeTranscriptExtractor.fetch(
                    youtubeId.get(), httpFetcher, uri -> parseAndValidatePublicUri(uri.toASCIIString()));
        }

        return fetchGenericWebPage(initialUri);
    }

    private ExtractedContent fetchTwitter(String twitterUrl) {
        Matcher matcher = TWITTER_STATUS_PATTERN.matcher(twitterUrl);
        if (!matcher.matches()) {
            return fetchViaJinaReader(twitterUrl, SourceKind.TWITTER);
        }

        String screenName = matcher.group(1);
        if (screenName == null || screenName.isBlank()) {
            screenName = "i";
        }
        String statusId = matcher.group(2);
        URI fxUri = URI.create("https://api.fxtwitter.com/" + screenName + "/status/" + statusId);

        try {
            FetchResponse response = httpFetcher.get(fxUri, "application/json");
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                Optional<ExtractedContent> parsed = parseFxTwitterJson(response.body(), twitterUrl);
                if (parsed.isPresent()) {
                    return parsed.get();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("Interrupted while fetching tweet.");
        } catch (Exception ignored) {
            // Fall through to Jina Reader fallback.
        }

        return fetchViaJinaReader(twitterUrl, SourceKind.TWITTER);
    }

    static Optional<ExtractedContent> parseFxTwitterJson(String jsonBody, String fallbackUrl) {
        if (jsonBody == null || jsonBody.isBlank()) {
            return Optional.empty();
        }

        JSONObject root = new JSONObject(jsonBody);
        JSONObject tweet = root.optJSONObject("tweet");
        if (tweet == null) {
            return Optional.empty();
        }

        JSONObject author = tweet.optJSONObject("author");
        String authorName = author != null ? author.optString("name", "").trim() : "";
        String handle = author != null ? author.optString("screen_name", "").trim() : "";
        String avatarUrl = author != null ? validHttpUrl(author.optString("avatar_url", null)) : null;

        String canonicalUrl = validHttpUrl(tweet.optString("url", null));
        if (canonicalUrl == null) {
            String id = tweet.optString("id", "").trim();
            canonicalUrl = (!handle.isEmpty() && !id.isEmpty())
                    ? "https://x.com/" + handle + "/status/" + id
                    : fallbackUrl;
        }

        StringBuilder content = new StringBuilder();
        String authorLabel = formatAuthor(authorName, handle);
        if (!authorLabel.isEmpty()) {
            content.append("Author: ").append(authorLabel).append("\n");
        }

        String tweetText = tweet.optString("text", "").trim();
        if (!tweetText.isEmpty()) {
            content.append(tweetText).append("\n");
        }

        String title = authorLabel.isEmpty() ? "Tweet" : "Tweet by " + authorLabel;
        String thumbnail = avatarUrl;

        // X Articles (long-form posts)
        JSONObject article = tweet.optJSONObject("article");
        if (article != null) {
            String articleTitle = article.optString("title", "").trim();
            if (!articleTitle.isEmpty()) {
                title = articleTitle;
                content.append("\nArticle Title: ").append(articleTitle).append("\n");
            }
            String articleBody = extractArticleBlocks(article);
            if (!articleBody.isEmpty()) {
                content.append(articleBody).append("\n");
            } else {
                String preview = article.optString("preview_text", "").trim();
                if (!preview.isEmpty()) {
                    content.append(preview).append("\n");
                }
            }
            JSONObject coverMedia = article.optJSONObject("cover_media");
            if (coverMedia != null) {
                JSONObject mediaInfo = coverMedia.optJSONObject("media_info");
                String coverUrl = mediaInfo != null
                        ? validHttpUrl(mediaInfo.optString("original_img_url", null))
                        : null;
                if (coverUrl != null) {
                    thumbnail = coverUrl;
                }
            }
        }

        // Quoted tweet context
        JSONObject quote = tweet.optJSONObject("quote");
        if (quote != null) {
            JSONObject quoteAuthor = quote.optJSONObject("author");
            String quoteAuthorLabel = quoteAuthor != null
                    ? formatAuthor(quoteAuthor.optString("name", "").trim(), quoteAuthor.optString("screen_name", "").trim())
                    : "";
            String quoteText = quote.optString("text", "").trim();
            if (!quoteText.isEmpty()) {
                content.append("\nQuoted tweet");
                if (!quoteAuthorLabel.isEmpty()) {
                    content.append(" by ").append(quoteAuthorLabel);
                }
                content.append(":\n").append(quoteText).append("\n");
            }
        }

        // Media alt text (helpful for image-heavy tweets/memes/screenshots)
        JSONObject media = tweet.optJSONObject("media");
        if (media != null) {
            JSONArray photos = media.optJSONArray("photos");
            if (photos != null) {
                for (int i = 0; i < photos.length(); i++) {
                    JSONObject photo = photos.optJSONObject(i);
                    if (photo != null) {
                        String altText = photo.optString("altText", "").trim();
                        if (!altText.isEmpty()) {
                            content.append("\nImage description: ").append(altText).append("\n");
                        }
                    }
                }
            }
        }

        // Poll options
        JSONObject poll = tweet.optJSONObject("poll");
        if (poll != null) {
            JSONArray choices = poll.optJSONArray("choices");
            if (choices != null && !choices.isEmpty()) {
                List<String> labels = new ArrayList<>();
                for (int i = 0; i < choices.length(); i++) {
                    JSONObject choice = choices.optJSONObject(i);
                    if (choice != null) {
                        String label = choice.optString("label", "").trim();
                        if (!label.isEmpty()) {
                            double pct = choice.optDouble("percentage", -1);
                            labels.add(pct >= 0 ? label + " (" + Math.round(pct) + "%)" : label);
                        }
                    }
                }
                if (!labels.isEmpty()) {
                    content.append("\nPoll: ").append(String.join(", ", labels)).append("\n");
                }
            }
        }

        String finalText = content.toString().trim();
        if (finalText.isEmpty() || finalText.equals("Author: " + authorLabel)) {
            return Optional.empty();
        }

        return Optional.of(new ExtractedContent(
                title,
                truncateContent(finalText),
                canonicalUrl,
                thumbnail,
                SourceKind.TWITTER
        ));
    }

    private static String extractArticleBlocks(JSONObject article) {
        JSONObject articleContent = article.optJSONObject("content");
        if (articleContent == null) {
            return "";
        }
        JSONArray blocks = articleContent.optJSONArray("blocks");
        if (blocks == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < blocks.length(); i++) {
            JSONObject block = blocks.optJSONObject(i);
            if (block != null) {
                String text = block.optString("text", "").trim();
                if (!text.isEmpty()) {
                    if (!sb.isEmpty()) {
                        sb.append("\n");
                    }
                    sb.append(text);
                }
            }
        }
        return sb.toString();
    }

    private static String formatAuthor(String name, String handle) {
        if (!name.isEmpty() && !handle.isEmpty()) {
            return name + " (@" + handle + ")";
        }
        if (!handle.isEmpty()) {
            return "@" + handle;
        }
        return name;
    }

    private ExtractedContent fetchGenericWebPage(URI initialUri) {
        URI currentUri = initialUri;
        FetchResponse response = null;

        try {
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                response = httpFetcher.get(currentUri, "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5");

                if (isRedirect(response.statusCode()) && response.location() != null && !response.location().isBlank()) {
                    if (hop == MAX_REDIRECTS) {
                        throw new IllegalArgumentException("That link redirected too many times.");
                    }
                    URI resolved;
                    try {
                        resolved = currentUri.resolve(response.location().trim());
                    } catch (IllegalArgumentException e) {
                        log.warn("Malformed redirect Location header from {}: {}", currentUri, response.location());
                        return fetchViaJinaReader(currentUri.toASCIIString(), sourceKindForHost(currentUri));
                    }
                    currentUri = parseAndValidatePublicUri(resolved.toASCIIString());

                    // Handle shortlinks like t.co redirecting to a Twitter/X post or YouTube video.
                    if (TWITTER_STATUS_PATTERN.matcher(currentUri.toASCIIString()).matches()) {
                        return fetchTwitter(currentUri.toASCIIString());
                    }
                    Optional<String> redirectedYoutubeId = YouTubeTranscriptExtractor.extractVideoId(currentUri);
                    if (redirectedYoutubeId.isPresent()) {
                        return YouTubeTranscriptExtractor.fetch(
                                redirectedYoutubeId.get(), httpFetcher, uri -> parseAndValidatePublicUri(uri.toASCIIString()));
                    }
                    continue;
                }
                break;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("Interrupted while fetching that link.");
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.debug("Direct fetch failed for {}, falling back to Jina Reader: {}", currentUri, e.getMessage());
            return fetchViaJinaReader(currentUri.toASCIIString(), sourceKindForHost(currentUri));
        }

        String finalUrl = currentUri.toASCIIString();
        SourceKind sourceKind = sourceKindForHost(currentUri);

        if (response == null || response.statusCode() < 200 || response.statusCode() >= 300) {
            return fetchViaJinaReader(finalUrl, sourceKind);
        }

        String contentType = response.contentType() == null
                ? ""
                : response.contentType().toLowerCase(Locale.ROOT);

        if (isBinaryContentType(contentType)) {
            throw new IllegalArgumentException("That link points to a binary/media file rather than readable text.");
        }

        if (contentType.contains("text/plain") || contentType.contains("application/json")) {
            String text = response.body() == null ? "" : response.body().trim();
            if (!text.isEmpty()) {
                return new ExtractedContent(
                        hostOf(finalUrl),
                        truncateContent(text),
                        finalUrl,
                        null,
                        sourceKind
                );
            }
        }

        if (contentType.isEmpty() || contentType.contains("html") || contentType.contains("xml")) {
            ExtractedContent htmlContent = extractFromHtml(response.body(), finalUrl, sourceKind);
            if (htmlContent.text().length() >= MIN_HTML_TEXT_CHARS) {
                return htmlContent;
            }
            // Sparse HTML often means JS-rendered SPA or bot wall; try Jina Reader fallback.
            try {
                ExtractedContent fallback = fetchViaJinaReader(finalUrl, sourceKind);
                if (fallback.text().length() > htmlContent.text().length()) {
                    String host = hostOf(finalUrl);
                    String title = (!fallback.title().isBlank() && !fallback.title().equals(host))
                            ? fallback.title()
                            : htmlContent.title();
                    String thumb = htmlContent.thumbnailUrl() != null ? htmlContent.thumbnailUrl() : fallback.thumbnailUrl();
                    return new ExtractedContent(title, fallback.text(), finalUrl, thumb, sourceKind);
                }
            } catch (IllegalArgumentException ignored) {
                // Keep whatever HTML text we did manage to extract if it's non-empty.
            }
            if (!htmlContent.text().isBlank()) {
                return htmlContent;
            }
        }

        return fetchViaJinaReader(finalUrl, sourceKind);
    }

    static ExtractedContent extractFromHtml(String html, String url, SourceKind sourceKind) {
        Document doc = Jsoup.parse(html == null ? "" : html, url);

        String title = firstNonBlank(
                metaContent(doc, "meta[property=og:title]"),
                metaContent(doc, "meta[name=twitter:title]"),
                doc.title(),
                textOfFirst(doc, "h1"),
                hostOf(url)
        );

        String thumbnail = validHttpUrl(firstNonBlank(
                metaContent(doc, "meta[property=og:image]"),
                metaContent(doc, "meta[name=twitter:image]")
        ));

        String description = firstNonBlank(
                metaContent(doc, "meta[property=og:description]"),
                metaContent(doc, "meta[name=description]"),
                metaContent(doc, "meta[name=twitter:description]")
        );

        doc.select("script, style, noscript, iframe, svg, canvas, nav, header, footer, aside, form, button, "
                + "[role=navigation], [role=banner], [role=contentinfo]").remove();

        Element root = doc.selectFirst("article");
        if (root == null) root = doc.selectFirst("main");
        if (root == null) root = doc.selectFirst("[role=main]");
        if (root == null) root = doc.body();

        String extracted = extractReadableText(root);
        if (extracted.isBlank() && !description.isBlank()) {
            extracted = description;
        }

        return new ExtractedContent(
                title,
                truncateContent(extracted),
                url,
                thumbnail,
                sourceKind
        );
    }

    private static String extractReadableText(Element root) {
        if (root == null) {
            return "";
        }
        Elements blocks = root.select("h1, h2, h3, h4, p, li, blockquote, pre");
        StringBuilder sb = new StringBuilder();
        for (Element block : blocks) {
            // Skip elements nested inside another selected block within root to avoid duplication.
            if (isNestedInsideSelectedBlock(block, root)) {
                continue;
            }
            String text = block.text().trim();
            if (!text.isEmpty()) {
                if (!sb.isEmpty()) {
                    sb.append("\n");
                }
                sb.append(text);
            }
        }
        String result = sb.toString().trim();
        if (result.length() < MIN_HTML_TEXT_CHARS) {
            String fallback = root.text().trim();
            if (fallback.length() > result.length()) {
                result = fallback;
            }
        }
        return result;
    }

    private static boolean isNestedInsideSelectedBlock(Element block, Element root) {
        for (Element p = block.parent(); p != null && p != root; p = p.parent()) {
            if (p.is("p, li, blockquote, pre")) {
                return true;
            }
        }
        return false;
    }

    private ExtractedContent fetchViaJinaReader(String targetUrl, SourceKind sourceKind) {
        URI jinaUri;
        try {
            jinaUri = URI.create("https://r.jina.ai/" + targetUrl);
        } catch (IllegalArgumentException e) {
            log.warn("Could not build Jina Reader URI for {}", targetUrl);
            throw new IllegalArgumentException("Couldn't fetch readable content from that link.");
        }
        try {
            FetchResponse response = httpFetcher.get(jinaUri, "text/plain");
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalArgumentException(
                        "Couldn't fetch readable content from that link (HTTP " + response.statusCode() + ").");
            }
            return parseJinaReaderResponse(response.body(), targetUrl, sourceKind);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("Interrupted while fetching that link.");
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Jina Reader fallback failed for {}: {}", targetUrl, e.getMessage());
            throw new IllegalArgumentException(
                    "Couldn't fetch readable content from that link (it may be unreachable, paywalled, or blocked).");
        }
    }

    static ExtractedContent parseJinaReaderResponse(String body, String targetUrl, SourceKind sourceKind) {
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException(
                    "Couldn't extract readable text from that link (it may be behind a login wall or paywall).");
        }

        String title = hostOf(targetUrl);
        String content = body.trim();

        int markerIdx = content.indexOf("Markdown Content:");
        if (markerIdx >= 0) {
            String header = content.substring(0, markerIdx);
            for (String line : header.split("\\R")) {
                if (line.startsWith("Title:")) {
                    String parsedTitle = line.substring("Title:".length()).trim();
                    if (!parsedTitle.isEmpty()) {
                        title = parsedTitle;
                    }
                    break;
                }
            }
            content = content.substring(markerIdx + "Markdown Content:".length()).trim();
        }

        if (content.isBlank()) {
            throw new IllegalArgumentException(
                    "Couldn't extract readable text from that link (it may be behind a login wall or paywall).");
        }

        return new ExtractedContent(
                title,
                truncateContent(content),
                targetUrl,
                null,
                sourceKind
        );
    }

    URI parseAndValidatePublicUri(String rawUrl) {
        URI uri;
        try {
            uri = new URI(rawUrl);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("That doesn't look like a valid URL.");
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("Only http:// and https:// links are supported.");
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("That URL is missing a valid host.");
        }

        String lowerHost = host.toLowerCase(Locale.ROOT);
        if (lowerHost.equals("localhost") || lowerHost.endsWith(".local") || lowerHost.endsWith(".internal")) {
            throw new IllegalArgumentException("Private or local network links are not allowed.");
        }

        try {
            InetAddress[] addresses = hostResolver.resolve(host);
            if (addresses == null || addresses.length == 0) {
                throw new IllegalArgumentException("Could not resolve host: " + host);
            }
            for (InetAddress address : addresses) {
                if (isBlockedAddress(address)) {
                    throw new IllegalArgumentException("Private or local network links are not allowed.");
                }
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not resolve host: " + host);
        }

        return uri;
    }

    static boolean isBlockedAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }

        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int first = bytes[0] & 0xFF;
            int second = bytes[1] & 0xFF;
            // 100.64.0.0/10 (Carrier-grade NAT / Tailscale)
            if (first == 100 && second >= 64 && second <= 127) {
                return true;
            }
            // 0.0.0.0/8
            if (first == 0) {
                return true;
            }
        } else if (bytes.length == 16) {
            int first = bytes[0] & 0xFF;
            // fc00::/7 (IPv6 Unique Local Address)
            if ((first & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRedirect(int statusCode) {
        return statusCode == 301 || statusCode == 302 || statusCode == 303
                || statusCode == 307 || statusCode == 308;
    }

    private static SourceKind sourceKindForHost(URI uri) {
        String host = uri.getHost();
        return (host != null && TWITTER_HOSTS.contains(host.toLowerCase(Locale.ROOT)))
                ? SourceKind.TWITTER
                : SourceKind.WEB;
    }

    private static String metaContent(Document doc, String selector) {
        Element el = doc.selectFirst(selector);
        return el == null ? "" : el.attr("content").trim();
    }

    private static String textOfFirst(Document doc, String selector) {
        Element el = doc.selectFirst(selector);
        return el == null ? "" : el.text().trim();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    public static String validHttpUrl(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() > MessageEmbed.URL_MAX_LENGTH
                || trimmed.chars().anyMatch(Character::isWhitespace)
                || !EmbedBuilder.URL_PATTERN.matcher(trimmed).matches()) {
            return null;
        }
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
                return null;
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                return null;
            }
            return trimmed;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    static String hostOf(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? "Link" : host.replaceFirst("^www\\.", "");
        } catch (Exception e) {
            return "Link";
        }
    }

    static String truncateContent(String text) {
        return truncateContent(text, MAX_CONTENT_CHARS);
    }

    static String truncateContent(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        String normalized = text.trim();
        if (normalized.length() <= maxChars) {
            return normalized;
        }
        return normalized.substring(0, maxChars) + "\n...[truncated]";
    }
}
