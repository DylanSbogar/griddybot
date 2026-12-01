package com.dylansbogar.griddybot.advent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Sends one window of chat to an AI model and parses the verdict, for the GTNH Advent Calendar.
 * Deliberately standalone (OpenRouterService is tied to conversation history + tools). The live bot uses the
 * OPENROUTER backend; the ANTHROPIC backend is only for the developer's own debug runs (see below).
 *
 * The judging rules live in src/main/resources/advent-calendar/rubric.md and are sent as-is. Only the mechanical
 * input/output format below is written here.
 */
public class AdventEvaluator {

    private static final String RUBRIC_RESOURCE = "/advent-calendar/rubric.md";
    private static final String OPENROUTER_URL = "https://openrouter.ai/api/v1/chat/completions";

    /** Mechanical format instructions, appended after the rubric. No judging rules belong here. */
    private static final String FORMAT_SPEC = """


            ## Input format

            The excerpt is oldest first, times in UTC. Each message is numbered like #12. "(reply to #n)" shows a
            reply. "⏎" marks a newline inside a message. "[attachment: name]" is a file the post can't show.

            ## Output format

            Pick the single best moment in the excerpt and score it using the scale above, then present it:
            - "quotes": 1-4 messages, in chronological order, each {"idx": <the # number>, "text": <text>}.
              The text MUST be copied verbatim from that message. It may be a trimmed part of the message, but never
              reworded, corrected, censored or invented, and keep the original punctuation and typos. Include only the
              messages needed for the moment to land.
            - "format": "single_quote" if one message stands alone, otherwise "exchange".
            - "link_idx": the # of the single most important message, which the post will link to.
            - "reason": one or two sentences saying why you gave that score, using the rubric.
            - "cut_off": "start", "end", or "none" if the moment seems cut off by the edge of the excerpt.
            - "safety": {"flag": true/false, "note": "..."}. Flag it ONLY if the moment contains a slur or hateful
              remark aimed at a group or an individual, or shares private personal info (an address, phone number,
              and so on). Do NOT flag crude humour, swearing, dark jokes, sexual jokes, or stereotypes about a
              place. This does NOT change the score.

            If nothing is any good, still return the best candidate you found, with its (low) score.

            Respond with ONLY a JSON object, no markdown fences, in exactly this shape:
            {"score": 0-10, "category": "funny|thought-provoking|memorable-stupid|none",
             "format": "single_quote|exchange", "quotes": [{"idx": 1, "text": ""}], "link_idx": 1,
             "reason": "", "cut_off": "none", "safety": {"flag": false, "note": ""}}
            """;

    /** Second-stage instructions, appended after the rubric, for choosing between moments that already passed. */
    private static final String RANK_SPEC = """


            ## Your task now: choose the best one

            You will be given several candidate moments for the Advent Calendar, numbered Candidate 1, Candidate 2 and
            so on. Each has already been judged good enough to post, and each shows who said what. Using the rubric
            above, decide which one is the BEST to post today: the one that best fits the group's humour and is the
            most memorable. Judge only the text shown. Do not favour a candidate for its position in the list.

            Respond with ONLY a JSON object, no markdown fences, in exactly this shape:
            {"ranking": [<every candidate number once, best first>], "reason": "one or two sentences on why the first
             beats the others"}
            """;

    // NOTE: the ANTHROPIC backend (and everything Anthropic-specific below) exists purely for the personal use of
    // the developer who has Anthropic API credits. It is not part of the shared/production config: the live bot
    // uses the OPENROUTER backend.
    public enum Backend { OPENROUTER, ANTHROPIC }

    private static final String ANTHROPIC_URL = "https://api.anthropic.com/v1/messages";
    private static final String ANTHROPIC_VERSION = "2023-06-01";

    public record Quote(int idx, String text) {}

    public record Result(double score, String category, String format, List<Quote> quotes, int linkIdx,
                         String reason, String cutOff, boolean safetyFlag, String safetyNote) {}

    public record Call(Result result, String rawContent, int promptTokens, int completionTokens, long millis) {}

    private final Backend backend;
    private final String apiKey;
    private final String model;
    private final String rubric;
    private final String systemPrompt;
    private final String rubricHash;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    public AdventEvaluator(Backend backend, String apiKey, String model, double passLine) {
        this.backend = backend;
        this.apiKey = apiKey;
        this.model = model;

        this.rubric = loadRubric().replace("{{PASS_LINE}}", trimNumber(passLine));
        this.systemPrompt = rubric + FORMAT_SPEC;
        this.rubricHash = sha8(rubric);
    }

    public Backend backend() {
        return backend;
    }

    public String model() {
        return model;
    }

    /** The exact system prompt that is sent to the model (rubric with the pass line filled in + format spec). */
    public String systemPrompt() {
        return systemPrompt;
    }

    /** Short hash of the rubric text so runs can be matched to the rubric version that produced them. */
    public String rubricHash() {
        return rubricHash;
    }

    private static String loadRubric() {
        try (InputStream in = AdventEvaluator.class.getResourceAsStream(RUBRIC_RESOURCE)) {
            if (in == null) throw new IllegalStateException("Rubric not found on classpath: " + RUBRIC_RESOURCE);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Could not read rubric " + RUBRIC_RESOURCE, e);
        }
    }

    private static String sha8(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d).substring(0, 8);
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String trimNumber(double d) {
        return d == Math.floor(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    record Raw(String text, int promptTokens, int completionTokens, long millis) {}

    /** How many times a failing AI call is tried before giving up, and the pause before each retry (grows). */
    private static final int MAX_AI_ATTEMPTS = 3;
    private static final long RETRY_PAUSE_MS = 2_000;

    /**
     * A failure worth trying again: the provider had a hiccup ("Provider returned error"), was rate limited, or the
     * network dropped. Bad keys, no credit and no access are not retryable, since trying again can't fix them.
     */
    static class RetryableAiException extends RuntimeException {
        RetryableAiException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** One plain system+user completion on whichever backend is configured, retried on transient failures. */
    private Raw complete(String system, String user) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try {
                return callOnce(system, user);
            } catch (RetryableAiException | java.io.IOException e) {
                if (attempt >= MAX_AI_ATTEMPTS) throw e;
                pause(RETRY_PAUSE_MS * attempt);
            }
        }
    }

    /** A single attempt. Package-private so tests can replace the network call. */
    Raw callOnce(String system, String user) throws Exception {
        return backend == Backend.ANTHROPIC ? callAnthropic(system, user) : callOpenRouter(system, user);
    }

    /** Waits between retries. Package-private so tests don't have to sleep. */
    void pause(long millis) throws InterruptedException {
        Thread.sleep(millis);
    }

    /**
     * Builds the exception for an error body, including everything the provider told us (the status, its error code
     * and the upstream provider's own message), because "Provider returned error" alone doesn't say what went wrong.
     */
    static RuntimeException aiError(String who, int httpStatus, JSONObject err) {
        StringBuilder msg = new StringBuilder(who + " error (HTTP " + httpStatus + "): " + err.optString("message", "unknown"));
        Object code = err.opt("code");
        if (code != null) msg.append(" [code ").append(code).append(']');
        JSONObject meta = err.optJSONObject("metadata");
        if (meta != null) {
            String provider = meta.optString("provider_name", "");
            if (!provider.isEmpty()) msg.append(" [provider ").append(provider).append(']');
            Object raw = meta.opt("raw");
            if (raw != null) {
                String text = String.valueOf(raw);
                msg.append(" [upstream: ").append(text.length() > 300 ? text.substring(0, 300) + "..." : text).append(']');
            }
        }
        int numericCode = err.optInt("code", httpStatus);
        boolean fatal = httpStatus == 401 || httpStatus == 402 || httpStatus == 403
                || numericCode == 401 || numericCode == 402 || numericCode == 403;
        return fatal ? new RuntimeException(msg.toString()) : new RetryableAiException(msg.toString(), null);
    }

    public Call evaluate(String transcript) throws Exception {
        Raw raw = complete(systemPrompt, transcript);
        return new Call(parse(raw.text()), raw.text(), raw.promptTokens(), raw.completionTokens(), raw.millis());
    }

    /** The model's ordering of several passing candidates. order holds candidate numbers (1-based), best first. */
    public record Ranking(List<Integer> order, String reason, String rawContent, int promptTokens,
                          int completionTokens, long millis) {}

    /**
     * Second-stage call: given several moments that already passed, ask which is the best to post.
     * candidates is the text block listing "Candidate 1 ...", "Candidate 2 ...". Uses the same rubric.
     */
    public Ranking rank(String candidates, int count) throws Exception {
        Raw raw = complete(rubric + RANK_SPEC, candidates);
        String content = raw.text();
        int s = content.indexOf('{');
        int e = content.lastIndexOf('}');
        if (s < 0 || e < s) throw new RuntimeException("No JSON object found in ranking output");
        JSONObject o = new JSONObject(content.substring(s, e + 1));

        List<Integer> order = new ArrayList<>();
        JSONArray arr = o.optJSONArray("ranking");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                int n = arr.optInt(i, -1);
                if (n >= 1 && n <= count && !order.contains(n)) order.add(n);
            }
        }
        for (int n = 1; n <= count; n++) if (!order.contains(n)) order.add(n); // anything the model omitted goes last
        return new Ranking(order, o.optString("reason", ""), content, raw.promptTokens(), raw.completionTokens(),
                raw.millis());
    }

    /**
     * Anthropic Messages API call. Anthropic-specific, purely for the personal use of the developer who has
     * Anthropic API credits (see the note on Backend above).
     */
    private Raw callAnthropic(String system, String user) throws Exception {
        JSONObject body = new JSONObject()
                .put("model", model)
                .put("max_tokens", 2000)
                .put("system", system)
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("role", "user").put("content", user)));

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(ANTHROPIC_URL))
                .timeout(Duration.ofSeconds(180))
                .header("x-api-key", apiKey)
                .header("anthropic-version", ANTHROPIC_VERSION)
                .header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();

        long start = System.currentTimeMillis();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        long millis = System.currentTimeMillis() - start;

        JSONObject json = new JSONObject(response.body());
        if (json.has("error")) {
            throw aiError("Anthropic", response.statusCode(), json.getJSONObject("error"));
        }
        StringBuilder text = new StringBuilder();
        JSONArray blocks = json.optJSONArray("content");
        if (blocks != null) {
            for (int i = 0; i < blocks.length(); i++) {
                JSONObject b = blocks.getJSONObject(i);
                if ("text".equals(b.optString("type"))) text.append(b.optString("text", ""));
            }
        }
        if (text.toString().isBlank()) {
            throw new RuntimeException("Model returned no text (stop_reason=" + json.optString("stop_reason") + ")");
        }
        JSONObject usage = json.optJSONObject("usage");
        int in = usage == null ? 0 : usage.optInt("input_tokens", 0);
        int out = usage == null ? 0 : usage.optInt("output_tokens", 0);
        return new Raw(text.toString(), in, out, millis);
    }

    private Raw callOpenRouter(String system, String user) throws Exception {
        JSONObject body = new JSONObject()
                .put("model", model)
                // Cap the answer. Without a cap some providers reserve the model's whole output limit for the
                // request and reject it; 4000 leaves room for a reasoning model's thinking plus our short JSON.
                .put("max_tokens", 4000)
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("role", "system").put("content", system))
                        .put(new JSONObject().put("role", "user").put("content", user)));

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(OPENROUTER_URL))
                .timeout(Duration.ofSeconds(180))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();

        long start = System.currentTimeMillis();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        long millis = System.currentTimeMillis() - start;

        JSONObject json = new JSONObject(response.body());
        if (json.has("error")) {
            throw aiError("OpenRouter", response.statusCode(), json.getJSONObject("error"));
        }
        JSONObject message = json.getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        String content = message.optString("content", null);
        if (content == null || content.isBlank()) {
            throw new RuntimeException("Model returned empty content: " + message);
        }
        JSONObject usage = json.optJSONObject("usage");
        int promptTokens = usage == null ? 0 : usage.optInt("prompt_tokens", 0);
        int completionTokens = usage == null ? 0 : usage.optInt("completion_tokens", 0);

        return new Raw(content, promptTokens, completionTokens, millis);
    }

    private static Result parse(String content) {
        int s = content.indexOf('{');
        int e = content.lastIndexOf('}');
        if (s < 0 || e < s) {
            throw new RuntimeException("No JSON object found in model output");
        }
        JSONObject o = new JSONObject(content.substring(s, e + 1));

        List<Quote> quotes = new ArrayList<>();
        JSONArray arr = o.optJSONArray("quotes");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject q = arr.optJSONObject(i);
                if (q != null) {
                    quotes.add(new Quote(q.optInt("idx", -1), q.optString("text", "")));
                }
            }
        }
        JSONObject safety = o.optJSONObject("safety");
        return new Result(
                o.optDouble("score", 0),
                o.optString("category", "none"),
                o.optString("format", "single_quote"),
                quotes,
                o.optInt("link_idx", -1),
                o.optString("reason", ""),
                o.optString("cut_off", "none"),
                safety != null && safety.optBoolean("flag", false),
                safety == null ? "" : safety.optString("note", ""));
    }

    /**
     * Checks the model didn't invent anything: every quote must point at a real message and be a verbatim
     * (whitespace-normalised) piece of it. Returns a list of problems; empty means verified.
     * lineTexts.get(i) is the text of message #(i+1).
     */
    public static List<String> verify(Result r, List<String> lineTexts) {
        List<String> problems = new ArrayList<>();
        if (r.quotes().isEmpty()) {
            problems.add("no quotes returned");
        }
        for (Quote q : r.quotes()) {
            if (q.idx() < 1 || q.idx() > lineTexts.size()) {
                problems.add("quote points at #" + q.idx() + " which doesn't exist (1.." + lineTexts.size() + ")");
                continue;
            }
            String actual = normalise(lineTexts.get(q.idx() - 1));
            String claimed = normalise(q.text());
            if (claimed.isEmpty()) {
                problems.add("quote #" + q.idx() + " is empty");
            } else if (!actual.contains(claimed)) {
                problems.add("quote #" + q.idx() + " is NOT verbatim. Claimed: \"" + q.text()
                        + "\" | Actual: \"" + lineTexts.get(q.idx() - 1) + "\"");
            }
        }
        if (r.linkIdx() < 1 || r.linkIdx() > lineTexts.size()) {
            problems.add("link_idx #" + r.linkIdx() + " doesn't exist");
        }
        return problems;
    }

    /**
     * Fixes a model that numbered its quotes wrongly but quoted real words. Models sometimes swap or shift the #
     * numbers while the text is still exactly what someone said. For each quote whose text is NOT in the message it
     * points at, this looks for the message that really contains that text (nearest to the number it gave) and
     * points the quote there. The text itself is never changed, so a made-up quote still fails verification. The
     * quotes are then put in chronological order, and exact duplicates dropped.
     */
    public static Result repair(Result r, List<String> lineTexts) {
        List<Quote> fixed = new ArrayList<>();
        for (Quote q : r.quotes()) {
            String claimed = normalise(q.text());
            boolean inPlace = q.idx() >= 1 && q.idx() <= lineTexts.size()
                    && !claimed.isEmpty() && normalise(lineTexts.get(q.idx() - 1)).contains(claimed);
            if (!inPlace && !claimed.isEmpty()) {
                int best = -1;
                for (int i = 1; i <= lineTexts.size(); i++) {
                    if (!normalise(lineTexts.get(i - 1)).contains(claimed)) continue;
                    if (best == -1 || Math.abs(i - q.idx()) < Math.abs(best - q.idx())) best = i;
                }
                if (best != -1) q = new Quote(best, q.text());
            }
            if (!fixed.contains(q)) fixed.add(q);
        }
        fixed.sort(java.util.Comparator.comparingInt(Quote::idx));
        return new Result(r.score(), r.category(), r.format(), fixed, r.linkIdx(), r.reason(), r.cutOff(),
                r.safetyFlag(), r.safetyNote());
    }

    private static String normalise(String s) {
        return s.replace("⏎", " ").replaceAll("\\s+", " ").trim();
    }
}
