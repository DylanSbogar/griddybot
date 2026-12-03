package com.dylansbogar.griddybot.utils;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
@RequiredArgsConstructor
public class TldrService {
    private static final int MAX_SUMMARY_CHARS = 3900;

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
            boolean link
    ) {
        public boolean twitter() {
            return sourceKind == ContentExtractorService.SourceKind.TWITTER;
        }

        public boolean youtube() {
            return sourceKind == ContentExtractorService.SourceKind.YOUTUBE;
        }
    }

    public TldrResult summarize(String rawInput) {
        if (rawInput == null || rawInput.isBlank()) {
            throw new IllegalArgumentException("Provide a link or some text to summarize.");
        }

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

        String summary;
        try {
            summary = openRouterService.complete(SYSTEM_PROMPT, userPrompt, ConversationService.SUMMARY_MODEL);
        } catch (Exception e) {
            throw new IllegalArgumentException("Couldn't generate a summary right now: " + e.getMessage());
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
                link
        );
    }

    private static String fitDescription(String summary) {
        if (summary.length() <= MAX_SUMMARY_CHARS) {
            return summary;
        }
        return summary.substring(0, MAX_SUMMARY_CHARS - 1) + "…";
    }
}
