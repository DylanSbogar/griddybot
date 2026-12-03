package com.dylansbogar.griddybot.utils;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONObject;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class TldrService {
    public static final String DEFAULT_MODEL = ConversationService.SUMMARY_MODEL;

    private static final int MAX_SUMMARY_CHARS = 3700;
    private static final int MAX_QUERY_CHARS = 500;
    private static final int MAX_ERROR_DETAIL_CHARS = 200;
    private static final String TLDR_MODEL = resolveModel(System.getenv("TLDR_MODEL"));

    static final String SYSTEM_PROMPT = """
            You are a concise TL;DR assistant for a Discord server.
            Summarize the provided content into 3 to 5 short, punchy bullet points using "- " bullets.
            Capture the key facts, main point, or punchline accurately without fluff or preamble like "Here is a summary:".
            If the content is very short (such as a brief tweet), 1 to 2 bullet points is fine.
            Keep the total response under 1500 characters.
            """;

    private final ContentExtractorService contentExtractorService;
    private final OpenRouterService openRouterService;

    public record TldrResult(
            String title,
            String summary,
            String sourceUrl,
            String thumbnailUrl,
            ContentExtractorService.SourceKind sourceKind,
            boolean link,
            String query
    ) {
        public boolean twitter() {
            return sourceKind == ContentExtractorService.SourceKind.TWITTER;
        }

        public boolean youtube() {
            return sourceKind == ContentExtractorService.SourceKind.YOUTUBE;
        }
    }

    static String activeModel() {
        return TLDR_MODEL;
    }

    static String resolveModel(String configured) {
        return (configured == null || configured.isBlank())
                ? DEFAULT_MODEL
                : configured.trim();
    }

    static JSONObject providerConfigForModel(String model) {
        return ConversationService.SUMMARY_MODEL.equals(model)
                ? ConversationService.summaryProviderConfig()
                : null;
    }

    static String buildSystemPrompt(String query) {
        if (query == null || query.isBlank()) {
            return SYSTEM_PROMPT;
        }
        return """
                You are a concise TL;DR assistant for a Discord server.
                Answer or summarize the provided content following the user's specific request below.
                Be accurate, direct, and skip fluff or preamble like "Here is a summary:".
                Unless the user asks for a different format (such as a single sentence), use short "- " bullet points.
                Keep the total response under 1500 characters.

                User's request: %s
                """.formatted(query);
    }

    public TldrResult summarize(String rawInput) {
        return summarize(rawInput, null);
    }

    public TldrResult summarize(String rawInput, String rawQuery) {
        if (rawInput == null || rawInput.isBlank()) {
            throw new IllegalArgumentException("Provide a link or some text to summarize.");
        }

        String normalizedQuery = normalizeQuery(rawQuery);
        Optional<String> url = contentExtractorService.extractUrl(rawInput);

        String title;
        String sourceUrl = null;
        String thumbnailUrl = null;
        ContentExtractorService.SourceKind sourceKind = ContentExtractorService.SourceKind.WEB;
        boolean link = url.isPresent();
        String userPrompt;

        if (link) {
            ContentExtractorService.ExtractedContent extracted = contentExtractorService.fetchUrl(url.get());
            title = extracted.title();
            sourceUrl = extracted.sourceUrl();
            thumbnailUrl = extracted.thumbnailUrl();
            sourceKind = extracted.sourceKind();

            StringBuilder prompt = new StringBuilder();
            if (title != null && !title.isBlank()) {
                prompt.append("Title: ").append(title).append("\n");
            }
            prompt.append("Source: ").append(sourceUrl).append("\n\n");
            prompt.append("Content:\n").append(extracted.text());
            userPrompt = prompt.toString();
        } else {
            title = "TL;DR";
            userPrompt = "Content:\n" + ContentExtractorService.truncateContent(rawInput);
        }

        String systemPrompt = buildSystemPrompt(normalizedQuery);
        JSONObject providerConfig = providerConfigForModel(TLDR_MODEL);
        String summary;
        try {
            summary = openRouterService.complete(systemPrompt, userPrompt, TLDR_MODEL, providerConfig);
        } catch (Exception e) {
            log.warn("OpenRouter summarization failed (model={}): {}", TLDR_MODEL, e.getMessage(), e);
            throw new IllegalArgumentException(formatAiError(e));
        }

        if (summary == null || summary.isBlank()) {
            throw new IllegalArgumentException("The AI returned an empty summary. Please try again.");
        }

        return new TldrResult(
                title,
                fitDescription(summary.trim()),
                sourceUrl,
                thumbnailUrl,
                sourceKind,
                link,
                normalizedQuery
        );
    }

    private static String normalizeQuery(String rawQuery) {
        if (rawQuery == null) {
            return null;
        }
        String cleaned = rawQuery.replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.length() > MAX_QUERY_CHARS) {
            return cleaned.substring(0, MAX_QUERY_CHARS - 1) + "…";
        }
        return cleaned;
    }

    private static String formatAiError(Exception e) {
        String detail = e.getMessage();
        if (detail == null || detail.isBlank() || !detail.startsWith("OpenRouter")) {
            return "Couldn't generate a summary right now. Please try again later.";
        }
        String singleLine = detail.replaceAll("\\s+", " ").trim();
        if (singleLine.length() > MAX_ERROR_DETAIL_CHARS) {
            singleLine = singleLine.substring(0, MAX_ERROR_DETAIL_CHARS - 1) + "…";
        }
        return "Couldn't generate a summary right now: " + singleLine;
    }

    private static String fitDescription(String summary) {
        if (summary.length() <= MAX_SUMMARY_CHARS) {
            return summary;
        }
        return summary.substring(0, MAX_SUMMARY_CHARS - 1) + "…";
    }
}
