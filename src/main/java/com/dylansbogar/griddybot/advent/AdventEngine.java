package com.dylansbogar.griddybot.advent;

import com.dylansbogar.griddybot.advent.AdventEvaluator.Call;
import com.dylansbogar.griddybot.advent.AdventEvaluator.Quote;
import com.dylansbogar.griddybot.advent.AdventEvaluator.Result;
import com.dylansbogar.griddybot.advent.AdventMemory.CheckedSpan;
import com.dylansbogar.griddybot.advent.AdventMemory.PostedMoment;
import com.dylansbogar.griddybot.advent.ChatHistory.ChatMessage;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.function.Consumer;

/**
 * The GTNH Advent Calendar algorithm. Used by both the live bot (AdventService) and the debug script.
 *
 *   attempt -> N random windows of 100 messages -> AI evaluates each -> verify the quotes -> pick the best of the
 *   ones that pass -> otherwise retry with fresh windows -> if every attempt fails, pick at random from the
 *   highest-rated candidates anyway (a below-the-bar quote is better than posting nothing).
 *
 * The engine never posts anything. It returns the text to post and reports every decision to the trace consumer.
 * Chat comes from a ChatHistory (Discord in production, a fake in tests) and the AI from an AdventEvaluator.
 */
public class AdventEngine {

    public static final ZoneId MELBOURNE = ZoneId.of("Australia/Melbourne");

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    /** Windows with fewer usable messages than this aren't worth an AI call. */
    private static final int MIN_USABLE_MESSAGES = 15;
    private static final int MAX_REROLLS = 5;
    private static final long REPEAT_PADDING_MS = 60L * 60 * 1000; // 1 hour either side of a posted moment

    /** Windows per attempt: 3, or 4 when a second channel is in range so both channels have a better chance. */
    private static final int WINDOWS_DEFAULT = 3;
    private static final int WINDOWS_MULTI_SOURCE = 4;

    /** If no window passes, the post is picked at random from this many highest-rated candidates. */
    private static final int FALLBACK_POOL = 3;

    /** Keeps a post under Discord's 2000 character limit even with long messages. */
    private static final int MAX_QUOTE_CHARS = 500;

    public static final double DEFAULT_THRESHOLD = 7;
    public static final double DEFAULT_MULTI_BONUS = 1.0; // added to the score when 3+ different people are in the moment
    public static final int DEFAULT_ATTEMPTS = 3;

    /**
     * Which year of history a December day's post draws from. Two posts a day (slot 1 at 9am, slot 2 at 12pm) from
     * the afternoon of 17 December, ending on Christmas Day:
     * day 1 = 2020 (the opening day; #gtnh only has about a week of 2020), 2-5 = 2021, 6-9 = 2022,
     * 10-13 = 2023, 14-17 (morning) = 2024, 17 (midday)-21 = 2025, 22-25 = 2026.
     * Days 1-17 ran with one post a day, which is why 17 December is split between two years.
     */
    public static int yearFor(int day, int slot) {
        if (day <= 1) return 2020;
        if (day <= 5) return 2021;
        if (day <= 9) return 2022;
        if (day <= 13) return 2023;
        if (day < 17 || (day == 17 && slot <= 1)) return 2024;
        if (day <= 21) return 2025;
        return 2026;
    }

    /** The year for a day's first (9am) post. Used by the debug tool's --day option. */
    public static int yearForDay(int day) {
        return yearFor(day, 1);
    }

    /**
     * windows: null = automatic (3, or 4 with two or more channels in range). seed: null = random.
     * year: null = the whole history of each channel. day is only used for display.
     */
    public record Settings(List<String> channelIds, Integer year, Integer day, int attempts, Integer windows,
                           double threshold, double multiBonus, boolean rejectFlagged, boolean showRaw, Long seed) {

        /** The settings the live bot uses for a given December day and post of that day (1 = 9am, 2 = 12pm). */
        public static Settings daily(List<String> channelIds, int day, int slot) {
            return new Settings(channelIds, yearFor(day, slot), day, DEFAULT_ATTEMPTS, null, DEFAULT_THRESHOLD,
                    DEFAULT_MULTI_BONUS, false, false, null);
        }
    }

    /**
     * The result: the text to post, plus what is needed to remember it. belowThreshold is true when nothing met the
     * bar and the quote is a random pick from the highest-rated candidates.
     */
    public record Outcome(String text, String link, String channelId, long spanStart, long spanEnd, double score,
                          boolean belowThreshold) {

        public PostedMoment toPostedMoment() {
            return new PostedMoment(channelId, spanStart, spanEnd, link);
        }
    }

    // ---- data --------------------------------------------------------------------------------------------------

    /** One usable message. idx is the #number the AI sees. */
    private record Line(int idx, ChatMessage msg, String text) {}

    /** A channel to draw windows from, with the part of its history that is in range (channel creation / year). */
    private record Source(ChatHistory.Channel channel, OffsetDateTime start, OffsetDateTime end) {}

    private record Window(int attempt, int number, String channelId, String channelName, OffsetDateTime pivot,
                          long firstMillis, long lastMillis, List<Line> lines, String transcript) {
        String label() {
            return "attempt " + attempt + " / window " + number + " #" + channelName + " (pivot " + pivot.format(FMT) + ")";
        }
    }

    /**
     * adjusted = the model's score plus any multi-person bonus; this is what is compared to the threshold.
     * eligible = the quotes verified, it isn't a repeat and it isn't rejected for safety. Only eligible candidates can
     * be posted, whether they pass the bar or are picked as the below-the-bar fallback.
     */
    private record Candidate(Window window, Result result, int people, double adjusted, String channelId,
                             long spanStart, long spanEnd, List<String> problems, boolean eligible, boolean passes,
                             String whyNot) {}

    // ---- state -------------------------------------------------------------------------------------------------

    private final ChatHistory history;
    private final AdventEvaluator evaluator; // null = fetch only (debug --no-ai)
    private final AdventMemory memory;
    private final Settings s;
    private final Consumer<String> trace;
    private final Random random;

    private final List<PostedMoment> posted = new ArrayList<>();

    /** [firstMillis, lastMillis] of every window fetched so far, per channel id, plus the memory's spans. */
    private final Map<String, List<long[]>> fetchedSpans = new HashMap<>();
    private int loadedChecked = 0;

    private int totalFetched = 0, totalAiCalls = 0, totalPromptTokens = 0, totalCompletionTokens = 0;
    private long totalAiMillis = 0;

    public AdventEngine(ChatHistory history, AdventEvaluator evaluator, AdventMemory memory, Settings settings,
                        Consumer<String> trace) {
        this.history = history;
        this.evaluator = evaluator;
        this.memory = memory;
        this.s = settings;
        this.trace = trace;
        this.random = settings.seed() == null ? new Random() : new Random(settings.seed());
    }

    private void t(String line) {
        trace.accept(line);
    }

    // ---- run ---------------------------------------------------------------------------------------------------

    /** Runs the whole algorithm. Returns what to post, or null if nothing could be evaluated at all. */
    public Outcome run() {
        // ---- step 0: sources (one or more channels) and each one's time range
        header("SETTINGS");
        List<Source> sources = new ArrayList<>();
        for (String id : s.channelIds()) {
            Optional<ChatHistory.Channel> found = history.channel(id);
            if (found.isEmpty()) {
                t("Channel " + id + " not found (is Griddy in that server / can it see the channel?)");
                continue;
            }
            ChatHistory.Channel channel = found.get();
            OffsetDateTime start = channel.created();
            OffsetDateTime end = OffsetDateTime.now(ZoneOffset.UTC);
            if (s.year() != null) {
                OffsetDateTime yStart = OffsetDateTime.of(s.year(), 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);
                OffsetDateTime yEnd = yStart.plusYears(1);
                if (yStart.isAfter(start)) start = yStart;
                if (yEnd.isBefore(end)) end = yEnd;
            }
            boolean inRange = start.isBefore(end);
            t("Source:    #" + channel.name() + " (created " + channel.created().format(FMT) + ")"
                    + (inRange ? "  range " + start.format(FMT) + " -> " + end.format(FMT)
                    : "  NOT USED: didn't exist in " + s.year()));
            if (inRange) sources.add(new Source(channel, start, end));
        }
        if (s.day() != null) t("Day:       Dec " + s.day() + " -> year " + s.year());
        t("Pivot:     " + (sources.size() > 1
                ? "each window picks one of the " + sources.size() + " sources at random (equal chance), then a random time in its range"
                : "random time in the range"));
        int windows = s.windows() != null ? s.windows()
                : (sources.size() > 1 ? WINDOWS_MULTI_SOURCE : WINDOWS_DEFAULT);
        t("Attempts:  up to " + s.attempts() + " x " + windows + " windows x 100 messages"
                + " (worst case " + (s.attempts() * windows * 100) + " messages)"
                + (s.windows() == null && sources.size() > 1 ? "  [4 windows because 2+ channels are in range]" : ""));
        t("Evaluator: " + (evaluator == null ? "OFF (--no-ai)" : evaluator.backend() + " / " + evaluator.model())
                + " | pass threshold: score >= " + s.threshold()
                + " | 3+ people bonus: +" + s.multiBonus()
                + " | reject safety-flagged: " + s.rejectFlagged()
                + " | seed: " + (s.seed() == null ? "random" : s.seed()));
        if (evaluator != null) {
            t("Rubric:    advent-calendar/rubric.md (hash " + evaluator.rubricHash() + ")");
            if (s.showRaw()) {
                t("--- full system prompt sent to the model ---\n" + evaluator.systemPrompt()
                        + "\n--- end system prompt ---");
            }
        }
        if (sources.isEmpty()) {
            t("No usable channel/range, nothing to do.");
            return null;
        }
        loadMemory();
        t("Memory:    " + posted.size() + " posted moment(s) and " + loadedChecked
                + " previously checked window(s) are avoided (windows that overlap are re-rolled before any AI call)");

        // ---- attempts
        List<Candidate> all = new ArrayList<>();
        for (int attempt = 1; attempt <= s.attempts(); attempt++) {
            header("ATTEMPT " + attempt + " / " + s.attempts());
            List<Candidate> scored = new ArrayList<>();

            for (int w = 1; w <= windows; w++) {
                Window window = fetchWindow(sources, attempt, w);
                if (window == null || evaluator == null) continue;
                Candidate c = evaluate(window);
                if (c != null) {
                    scored.add(c);
                    all.add(c);
                }
            }

            // ---- decision for this attempt
            t("\n>> DECISION (attempt " + attempt + ")");
            if (scored.isEmpty()) {
                t("   No scorable windows this attempt.");
                continue;
            }
            for (Candidate c : scored) {
                t("   " + c.window().label() + ": score " + c.adjusted()
                        + (c.passes() ? "  PASS" : "  fail (" + c.whyNot() + ")"));
            }
            Candidate winner = pickWinner(scored);
            if (winner != null) {
                t("   Winner: " + winner.window().label() + " with score " + winner.adjusted());
                header("MESSAGE OF THE DAY (attempt " + attempt + ")");
                Outcome outcome = outcome(winner, false);
                t(outcome.text());
                summary();
                return outcome;
            }
            t("   Nothing met the bar" + (attempt < s.attempts() ? ", retrying with fresh windows." : "."));
        }

        // ---- no window met the bar: a below-the-bar quote is better than nothing, so pick at random from the
        // highest-rated candidates.
        List<Candidate> pool = all.stream()
                .filter(Candidate::eligible)
                .sorted(Comparator.comparingDouble(Candidate::adjusted).reversed())
                .limit(FALLBACK_POOL)
                .toList();
        if (pool.isEmpty()) {
            header("NOTHING TO POST");
            t("No window could be evaluated into a usable, verified quote, so there is nothing real to post.");
            summary();
            return null;
        }
        header("NO WINDOW MET THE BAR: RANDOM PICK FROM THE TOP " + pool.size());
        for (Candidate c : pool) {
            t("   " + c.window().label() + ": score " + c.adjusted() + " (" + c.whyNot() + ")");
        }
        Candidate pick = pool.get(random.nextInt(pool.size()));
        t("   Picked at random: " + pick.window().label() + " with score " + pick.adjusted());
        Outcome outcome = outcome(pick, true);
        t(outcome.text());
        summary();
        return outcome;
    }

    private Outcome outcome(Candidate c, boolean belowThreshold) {
        List<Line> lines = c.window().lines();
        int li = c.result().linkIdx();
        String link = li >= 1 && li <= lines.size() ? lines.get(li - 1).msg().jumpUrl() : "";
        return new Outcome(render(c), link, c.channelId(), c.spanStart(), c.spanEnd(), c.adjusted(), belowThreshold);
    }

    // ---- memory ------------------------------------------------------------------------------------------------

    private void loadMemory() {
        for (PostedMoment p : memory.posted()) {
            posted.add(p);
            // A posted moment also blocks windows around it (+/- the padding), before any AI call.
            fetchedSpans.computeIfAbsent(p.channelId(), k -> new ArrayList<>())
                    .add(new long[]{p.start() - REPEAT_PADDING_MS, p.end() + REPEAT_PADDING_MS});
        }
        for (CheckedSpan c : memory.checked()) {
            fetchedSpans.computeIfAbsent(c.channelId(), k -> new ArrayList<>()).add(new long[]{c.start(), c.end()});
            loadedChecked++;
        }
    }

    private PostedMoment findRepeat(String channelId, long start, long end) {
        for (PostedMoment p : posted) {
            if (p.channelId().equals(channelId)
                    && start - REPEAT_PADDING_MS <= p.end() && end + REPEAT_PADDING_MS >= p.start()) {
                return p;
            }
        }
        return null;
    }

    // ---- step: fetch -------------------------------------------------------------------------------------------

    private Window fetchWindow(List<Source> sources, int attempt, int number) {
        // Pick a source and a pivot, then fetch. If the window overlaps one already fetched (this run or earlier
        // days) in the same channel, re-roll (up to MAX_REROLLS times) so we don't evaluate the same chat twice.
        ChatHistory.Channel channel;
        OffsetDateTime pivot;
        List<ChatMessage> raw;
        long t0;
        int rerolls = 0;
        while (true) {
            Source source = sources.get(random.nextInt(sources.size()));
            channel = source.channel();
            long ms = source.start().toInstant().toEpochMilli()
                    + (long) (random.nextDouble()
                    * (source.end().toInstant().toEpochMilli() - source.start().toInstant().toEpochMilli()));
            pivot = OffsetDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneOffset.UTC);
            t("\n[window " + number + "] #" + channel.name() + ", pivot " + pivot.format(FMT));

            // A pivot that is already inside chat we have checked can't give a new window, so re-roll without
            // spending a Discord request on it.
            if (insideKnownSpan(channel.id(), ms)) {
                if (rerolls >= MAX_REROLLS) {
                    t("  still inside already-checked chat after " + MAX_REROLLS
                            + " re-rolls: this range looks used up, skipping this window");
                    return null;
                }
                rerolls++;
                t("  pivot is inside chat already checked, re-rolling without fetching (" + rerolls + "/" + MAX_REROLLS + ")");
                continue;
            }

            t0 = System.currentTimeMillis();
            raw = history.around(channel.id(), ms); // oldest first
            totalFetched += raw.size();

            if (raw.isEmpty() || !overlapsEarlierWindow(channel.id(), raw)) break;
            if (rerolls >= MAX_REROLLS) {
                // Nothing new left in the range. Re-evaluating chat that was already checked would only repeat
                // the same verdict, so skip this window instead of spending an AI call on it.
                t("  still overlaps an already-checked window after " + MAX_REROLLS
                        + " re-rolls: this range looks used up, skipping this window");
                return null;
            }
            rerolls++;
            t("  overlaps a window already checked (this run or earlier days) or a posted moment, re-rolling pivot ("
                    + rerolls + "/" + MAX_REROLLS + ")");
        }
        long first = 0, last = 0;
        if (!raw.isEmpty()) {
            first = raw.get(0).time().toInstant().toEpochMilli();
            last = raw.get(raw.size() - 1).time().toInstant().toEpochMilli();
            // Remember it for the rest of this run. It is only saved to the memory once it has actually been
            // evaluated (or found too thin to be worth it), so a window whose AI call failed is not lost for later.
            fetchedSpans.computeIfAbsent(channel.id(), k -> new ArrayList<>()).add(new long[]{first, last});
        }

        // Filter: drop bots, system messages (joins, pins...) and messages with no text and no attachments.
        int bots = 0, system = 0, empty = 0;
        List<Line> lines = new ArrayList<>();
        for (ChatMessage m : raw) {
            if (m.bot()) { bots++; continue; }
            if (m.system()) { system++; continue; }
            StringBuilder text = new StringBuilder(m.text());
            for (String attachment : m.attachmentNames()) {
                if (text.length() > 0) text.append(' ');
                text.append("[attachment: ").append(attachment).append(']');
            }
            if (text.toString().isBlank()) { empty++; continue; }
            lines.add(new Line(lines.size() + 1, m, text.toString().replace("\n", " ⏎ ")));
        }

        long authors = lines.stream().map(l -> l.msg().authorId()).distinct().count();
        String span = "n/a";
        if (!raw.isEmpty()) {
            OffsetDateTime firstTime = raw.get(0).time();
            OffsetDateTime lastTime = raw.get(raw.size() - 1).time();
            double hours = (lastTime.toEpochSecond() - firstTime.toEpochSecond()) / 3600.0;
            span = firstTime.format(FMT) + " -> " + lastTime.format(FMT) + String.format(" (%.1fh)", hours);
        }
        t("  fetched " + raw.size() + " in " + (System.currentTimeMillis() - t0) + "ms | usable "
                + lines.size() + " (dropped: bots " + bots + ", system " + system + ", empty " + empty + ") | "
                + authors + " authors");
        t("  span " + span);

        if (lines.size() < MIN_USABLE_MESSAGES) {
            t("  SKIP: only " + lines.size() + " usable messages (< " + MIN_USABLE_MESSAGES + "), not worth an AI call.");
            if (!raw.isEmpty()) memory.recordChecked(channel.id(), first, last); // nothing there, so never look again
            return null;
        }

        Window window = new Window(attempt, number, channel.id(), channel.name(), pivot, first, last, lines,
                buildTranscript(lines));
        if (s.showRaw()) {
            t("  --- transcript sent to the model ---\n" + window.transcript() + "\n  --- end transcript ---");
        } else {
            t("  preview: " + preview(lines.get(0)) + "  ...  " + preview(lines.get(lines.size() - 1)));
        }
        return window;
    }

    private boolean insideKnownSpan(String channelId, long millis) {
        for (long[] span : fetchedSpans.getOrDefault(channelId, List.of())) {
            if (millis >= span[0] && millis <= span[1]) return true;
        }
        return false;
    }

    private boolean overlapsEarlierWindow(String channelId, List<ChatMessage> raw) {
        long first = raw.get(0).time().toInstant().toEpochMilli();
        long last = raw.get(raw.size() - 1).time().toInstant().toEpochMilli();
        for (long[] span : fetchedSpans.getOrDefault(channelId, List.of())) {
            if (first <= span[1] && last >= span[0]) return true;
        }
        return false;
    }

    private String buildTranscript(List<Line> lines) {
        Map<String, Integer> idxById = new HashMap<>();
        for (Line l : lines) idxById.put(l.msg().id(), l.idx());

        StringBuilder sb = new StringBuilder("Chat excerpt (oldest first):\n");
        String lastDay = "";
        for (Line l : lines) {
            String day = l.msg().time().format(DAY);
            if (!day.equals(lastDay)) {
                sb.append("--- ").append(day).append(" ---\n");
                lastDay = day;
            }
            sb.append('#').append(l.idx()).append(" [").append(l.msg().time().format(TIME)).append("] ")
                    .append(l.msg().authorName());
            String replyTo = l.msg().replyToId();
            if (replyTo != null && idxById.containsKey(replyTo)) {
                sb.append(" (reply to #").append(idxById.get(replyTo)).append(')');
            }
            sb.append(": ").append(l.text()).append('\n');
        }
        return sb.toString();
    }

    // ---- step: evaluate ----------------------------------------------------------------------------------------

    private Candidate evaluate(Window window) {
        t("  -> asking " + evaluator.model() + " ...");
        Call call;
        try {
            call = evaluator.evaluate(window.transcript());
        } catch (Exception e) {
            t("  AI call FAILED: " + e.getMessage());
            return null;
        }
        totalAiCalls++;
        totalPromptTokens += call.promptTokens();
        totalCompletionTokens += call.completionTokens();
        totalAiMillis += call.millis();

        // The AI answered, so this chat has now been evaluated: remember it so later days don't check it again.
        memory.recordChecked(window.channelId(), window.firstMillis(), window.lastMillis());

        // A model sometimes swaps or shifts the # numbers while quoting real words; point each quote at the message
        // that really says it. Made-up text is left alone and still fails verification below.
        List<String> lineTexts = window.lines().stream().map(Line::text).toList();
        Result r = AdventEvaluator.repair(call.result(), lineTexts);
        if (!r.quotes().equals(call.result().quotes())) {
            t("  note: the model mis-numbered some quotes; matched them to the messages that really say them");
        }
        t("  <- " + call.millis() + "ms, " + call.promptTokens() + " prompt + "
                + call.completionTokens() + " completion tokens");
        if (s.showRaw()) {
            t("  --- raw model output ---\n" + call.rawContent() + "\n  --- end raw ---");
        }
        t("  verdict: score=" + r.score() + " category=" + r.category()
                + " format=" + r.format() + " cut_off=" + r.cutOff());
        t("  reason:  " + r.reason());
        for (Quote q : r.quotes()) {
            Line l = q.idx() >= 1 && q.idx() <= window.lines().size() ? window.lines().get(q.idx() - 1) : null;
            t("  quote #" + q.idx() + (l == null ? "" : " (" + l.msg().authorName() + ")") + ": " + q.text());
        }
        if (r.linkIdx() >= 1 && r.linkIdx() <= window.lines().size()) {
            t("  link: " + window.lines().get(r.linkIdx() - 1).msg().jumpUrl());
        }
        if (r.safetyFlag()) t("  SAFETY FLAG: " + r.safetyNote());

        List<String> problems = AdventEvaluator.verify(r, lineTexts);
        t("  verification: " + (problems.isEmpty() ? "OK, all quotes are verbatim" : "FAILED"));
        problems.forEach(p -> t("    - " + p));

        // Multi-person bonus: a moment where 3+ different people play off each other scores a bit higher.
        List<ChatMessage> quoted = r.quotes().stream()
                .filter(q -> q.idx() >= 1 && q.idx() <= window.lines().size())
                .map(q -> window.lines().get(q.idx() - 1).msg()).toList();
        int people = (int) quoted.stream().map(ChatMessage::authorId).distinct().count();
        double bonus = people >= 3 ? s.multiBonus() : 0;
        double adjusted = r.score() + bonus;
        t("  people in the moment: " + people + (bonus > 0
                ? "  -> +" + bonus + " bonus, adjusted score " + adjusted : "  (no bonus)"));

        // Repeat check: where are the quoted messages, and has a moment there already been posted?
        String channelId = quoted.isEmpty() ? "" : quoted.get(0).channelId();
        long spanStart = quoted.stream().mapToLong(m -> m.time().toInstant().toEpochMilli()).min().orElse(0);
        long spanEnd = quoted.stream().mapToLong(m -> m.time().toInstant().toEpochMilli()).max().orElse(0);
        PostedMoment repeat = quoted.isEmpty() ? null : findRepeat(channelId, spanStart, spanEnd);
        if (repeat != null) t("  REPEAT: overlaps a moment already posted: " + repeat.link());

        // Pass/fail rules (kept in one place so they are easy to tweak).
        boolean eligible = problems.isEmpty() && repeat == null && !(s.rejectFlagged() && r.safetyFlag());
        String whyNot = null;
        if (adjusted < s.threshold()) whyNot = "score " + adjusted + " < threshold " + s.threshold();
        else if (!problems.isEmpty()) whyNot = "quote verification failed";
        else if (repeat != null) whyNot = "already posted before";
        else if (s.rejectFlagged() && r.safetyFlag()) whyNot = "safety flag";
        // A candidate that is only below the bar is still eligible for the below-the-bar fallback pick;
        // whyNot just says why it did not pass.
        return new Candidate(window, r, people, adjusted, channelId, spanStart, spanEnd, problems, eligible,
                whyNot == null, whyNot);
    }

    // ---- step: pick the winner ---------------------------------------------------------------------------------

    /**
     * One passing window wins outright. If several pass, the model scores tend to tie (they clump at the pass
     * line), so a second call shows the model just the passing moments and asks which is best. If that call fails
     * we fall back to the highest score (ties keep fetch order).
     */
    private Candidate pickWinner(List<Candidate> scored) {
        List<Candidate> passing = scored.stream().filter(Candidate::passes).toList();
        if (passing.isEmpty()) return null;
        if (passing.size() == 1) return passing.get(0);

        Candidate byScore = passing.stream().max(Comparator.comparingDouble(Candidate::adjusted)).orElseThrow();

        // Shuffle (seeded) so list position can't bias the model; print the mapping so the trace is readable.
        List<Candidate> shuffled = new ArrayList<>(passing);
        Collections.shuffle(shuffled, random);
        StringBuilder prompt = new StringBuilder();
        t("   " + passing.size() + " windows passed. Asking the model to rank them:");
        for (int i = 0; i < shuffled.size(); i++) {
            Candidate c = shuffled.get(i);
            List<Line> lines = c.window().lines();
            prompt.append("Candidate ").append(i + 1).append(" (").append(c.people()).append(" people):\n");
            for (Quote q : c.result().quotes()) {
                if (q.idx() < 1 || q.idx() > lines.size()) continue;
                prompt.append(lines.get(q.idx() - 1).msg().authorName()).append(": ")
                        .append(q.text()).append('\n');
            }
            prompt.append('\n');
            t("     Candidate " + (i + 1) + " = " + c.window().label() + ", model score " + c.adjusted());
        }
        if (s.showRaw()) {
            t("   --- ranking prompt ---\n" + prompt + "   --- end ranking prompt ---");
        }

        try {
            AdventEvaluator.Ranking ranking = evaluator.rank(prompt.toString(), shuffled.size());
            totalAiCalls++;
            totalPromptTokens += ranking.promptTokens();
            totalCompletionTokens += ranking.completionTokens();
            totalAiMillis += ranking.millis();
            t("   <- " + ranking.millis() + "ms, " + ranking.promptTokens() + " prompt + "
                    + ranking.completionTokens() + " completion tokens");
            if (s.showRaw()) {
                t("   --- raw ranking output ---\n" + ranking.rawContent() + "\n   --- end raw ---");
            }
            StringBuilder order = new StringBuilder();
            for (int n : ranking.order()) order.append(order.length() == 0 ? "" : " > ").append("Candidate ").append(n);
            t("   ranking: " + order);
            t("   reason:  " + ranking.reason());
            return shuffled.get(ranking.order().get(0) - 1);
        } catch (Exception e) {
            t("   Ranking call FAILED (" + e.getMessage() + "), falling back to highest score.");
            return byScore;
        }
    }

    // ---- step: render ------------------------------------------------------------------------------------------

    private String render(Candidate c) {
        Result r = c.result();
        List<Line> lines = c.window().lines();
        StringBuilder sb = new StringBuilder();
        sb.append("The GTNH Advent Calendar ").append(ZonedDateTime.now(MELBOURNE).getYear()).append("\n\n");
        sb.append("Message of the Day:\n");

        // Only render quotes that point at real messages.
        List<Quote> valid = r.quotes().stream().filter(q -> q.idx() >= 1 && q.idx() <= lines.size()).toList();
        boolean oneVoice = valid.stream().map(q -> lines.get(q.idx() - 1).msg().authorId()).distinct().count() <= 1;
        // Share a fixed budget between the quotes so the whole post stays under Discord's 2000 character limit.
        int perQuote = Math.min(MAX_QUOTE_CHARS, 1500 / Math.max(1, valid.size()));
        for (Quote q : valid) {
            String author = lines.get(q.idx() - 1).msg().authorName();
            String quoteText = q.text();
            if (quoteText.length() > perQuote) quoteText = quoteText.substring(0, perQuote - 1) + "…";
            String text = quoteText.replace(" ⏎ ", "\n> ").replace("⏎", "\n> ");
            sb.append("> ").append(oneVoice ? "" : author + ": ").append(text).append('\n');
        }
        Line link = r.linkIdx() >= 1 && r.linkIdx() <= lines.size() ? lines.get(r.linkIdx() - 1)
                : (valid.isEmpty() ? null : lines.get(valid.get(valid.size() - 1).idx() - 1));
        if (link != null) sb.append("[Link](").append(link.msg().jumpUrl()).append(")\n");
        if (!valid.isEmpty() && oneVoice) {
            Line first = lines.get(valid.get(0).idx() - 1);
            sb.append("- ").append(first.msg().authorName())
                    .append(" (").append(first.msg().time().format(DAY)).append(")\n");
        } else if (!valid.isEmpty()) {
            sb.append("(").append(lines.get(valid.get(0).idx() - 1).msg().time().format(DAY)).append(")\n");
        }
        return sb.toString();
    }

    // ---- helpers -----------------------------------------------------------------------------------------------

    private void summary() {
        t("\n--- run summary ---");
        t("messages fetched: " + totalFetched + " | AI calls: " + totalAiCalls + " | tokens: "
                + totalPromptTokens + " prompt + " + totalCompletionTokens + " completion | AI time: "
                + totalAiMillis + "ms");
    }

    private void header(String title) {
        t("\n==================== " + title + " ====================");
    }

    private static String preview(Line l) {
        String text = l.text();
        return "[" + l.msg().time().format(TIME) + "] " + l.msg().authorName() + ": "
                + (text.length() > 50 ? text.substring(0, 50) + "..." : text);
    }
}
