package com.dylansbogar.griddybot.advent;

import com.dylansbogar.griddybot.repositories.AdventCheckedWindowRepository;
import com.dylansbogar.griddybot.repositories.AdventPostRepository;
import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.Month;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The GTNH Advent Calendar: from 1 to 25 December, post quotes from the server's history to #actually-gtnh at 9am
 * and 12pm Melbourne time, then a Christmas message at 6pm on Christmas Day. The scheduling lives in BotConfig; the
 * picking is AdventEngine; this class ties them to Discord and Postgres.
 *
 * Time zone: everything uses Australia/Melbourne, so daylight saving is handled by the zone rules (December is
 * AEDT, UTC+11). Outside 1-25 December nothing happens.
 *
 * Each post of the day is a slot (1 = 9am quote, 2 = 12pm quote, 3 = Christmas message). Each slot posts at most once,
 * even across restarts and hourly retries: the slot is reserved in the database (unique post date + slot) BEFORE the
 * message is sent. A restart, a retry, a database hiccup after sending, or a second bot instance can therefore never
 * post it a second time. If sending fails, the reservation is released so it can retry.
 */
@Slf4j
@Service
public class AdventService {
    private static final String OPENROUTER_API_KEY = System.getenv("OPENROUTER_API_KEY");
    /**
     * The AI model, through OpenRouter. The rubric was tuned on Claude Haiku 5.5, so that is the default (it is also
     * cheaper than minimax-m2.7 on OpenRouter). minimax-m2.7 has a single upstream provider (Groq), so a hiccup there
     * with no fallback surfaced as "Provider returned error" and the first run on 1 December failed. Other models
     * may score a little differently.
     */
    private static final String MODEL = env("ADVENT_MODEL", "anthropic/claude-haiku-5.5");
    /** Where the daily post goes. Defaults to #actually-gtnh; override to test somewhere else. */
    static final String POST_CHANNEL_ID = env("ADVENT_POST_CHANNEL_ID", "1522585815740321914");

    /** The channels history is drawn from: #gtnh and #actually-gtnh. #general is deliberately not scanned. */
    private static final List<String> SOURCE_CHANNEL_IDS = List.of("791510841446236181", "1522585815740321914");

    /** A post of the day: its slot number in advent_posts and the Melbourne hour it is due from. */
    record Slot(int number, int hour, String name) {}

    static final Slot MORNING = new Slot(1, 9, "9am quote");
    static final Slot MIDDAY = new Slot(2, 12, "12pm quote");
    static final Slot CHRISTMAS = new Slot(3, 18, "Christmas message");
    /** The quote slots, in order. */
    static final List<Slot> QUOTE_SLOTS = List.of(MORNING, MIDDAY);

    /** Christmas Day: the last day of the calendar, and the day of the Christmas message. */
    static final int LAST_DAY = 25;

    /** Runs the algorithm for a December day's quote slot. A seam so tests can replace the AI and Discord parts. */
    @FunctionalInterface
    interface EngineRunner {
        AdventEngine.Outcome run(JDA jda, int day, int slot, AdventMemory memory) throws Exception;
    }

    private final AdventPostRepository postRepo;
    private final AdventCheckedWindowRepository checkedRepo;
    private final Clock clock;
    private final EngineRunner engineRunner;

    private final AtomicBoolean running = new AtomicBoolean(false);

    /**
     * Runs that posted nothing, per day and slot. It retries hourly, but not forever: after MAX_FAILED_RUNS_PER_DAY a
     * slot stops for the day, so a broken AI key or provider can't keep spending calls until 8pm, or on every restart
     * loop. Kept in memory, so restarting the bot gives it a fresh set of tries once someone has fixed the cause.
     */
    static final int MAX_FAILED_RUNS_PER_DAY = 4;
    private record SlotKey(LocalDate date, int slot) {}
    private final Map<SlotKey, Integer> failedRuns = new ConcurrentHashMap<>();

    /**
     * The schema fix is a parameter only so it runs first: it drops the old one-post-a-day constraint, which would
     * otherwise refuse the 12pm post.
     */
    @Autowired
    public AdventService(AdventPostRepository postRepo, AdventCheckedWindowRepository checkedRepo,
                         AdventSchemaFix schemaFix) {
        this(postRepo, checkedRepo, Clock.system(AdventEngine.MELBOURNE), null);
    }

    AdventService(AdventPostRepository postRepo, AdventCheckedWindowRepository checkedRepo, Clock clock,
                  EngineRunner engineRunner) {
        this.postRepo = postRepo;
        this.checkedRepo = checkedRepo;
        this.clock = clock;
        this.engineRunner = engineRunner != null ? engineRunner : this::runWithOpenRouter;
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    /**
     * Logs the Advent Calendar's configuration once at startup, so a glance at the log shows whether it is set up
     * (and what it will do) without waiting for December. Never logs the key itself.
     */
    public void logStartup() {
        ZonedDateTime now = ZonedDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        log.info("Advent Calendar: posts quotes at {}:00 and {}:00 Melbourne time from 1 to {} December, plus a "
                        + "Christmas message at {}:00 on the {}th (now {}, zone {}), to channel {}; model {}; "
                        + "OPENROUTER_API_KEY {}; reading from channels {}; already posted today: 9am {}, 12pm {}",
                MORNING.hour(), MIDDAY.hour(), LAST_DAY, CHRISTMAS.hour(), LAST_DAY, now.toLocalDateTime(),
                now.getZone(), POST_CHANNEL_ID, MODEL,
                OPENROUTER_API_KEY == null || OPENROUTER_API_KEY.isBlank() ? "NOT SET" : "set", SOURCE_CHANNEL_IDS,
                postRepo.existsByPostDateAndSlot(today, MORNING.number()),
                postRepo.existsByPostDateAndSlot(today, MIDDAY.number()));
    }

    /**
     * Posts the next post that is due today and not posted yet: the 9am quote, the 12pm quote, or (at 6pm on
     * Christmas Day) the Christmas message. Only 1-25 December. Safe to call as often as you like (it is called hourly
     * from 9am to 8pm as a retry, and once at startup): it does nothing when there is nothing to do. One post per
     * call, so if the bot was down over both quote times they go out an hour apart rather than back to back.
     */
    public void postToday(JDA jda) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        if (now.getMonth() != Month.DECEMBER || now.getDayOfMonth() > LAST_DAY) {
            log.debug("Advent Calendar: not 1-{} December in Melbourne ({}), nothing to do.", LAST_DAY,
                    now.toLocalDate());
            return;
        }

        LocalDate today = now.toLocalDate();
        Slot slot = nextDueSlot(now);
        if (slot == null) {
            log.debug("Advent Calendar: nothing due at {} on {} (not yet time, already posted, or gave up).",
                    now.toLocalTime(), today);
            return;
        }
        if (!running.compareAndSet(false, true)) { // a run is already in progress
            log.debug("Advent Calendar: a run is already in progress, skipping this tick.");
            return;
        }

        try {
            if (postRepo.existsByPostDateAndSlot(today, slot.number())) return;

            // Check we can actually post BEFORE spending any AI calls on picking a quote. A missing channel or a
            // missing Send Messages permission would otherwise only show up after all the work was done.
            jda.awaitReady();
            TextChannel channel = jda.getTextChannelById(POST_CHANNEL_ID);
            if (channel == null) {
                log.error("Advent Calendar: post channel {} not found (is Griddy in that server and can it see the "
                        + "channel?), so nothing was picked or posted. Check ADVENT_POST_CHANNEL_ID.", POST_CHANNEL_ID);
                return;
            }
            if (!channel.canTalk()) {
                log.error("Advent Calendar: Griddy can't send messages in #{} ({}). It needs View Channel and Send "
                        + "Messages there, so nothing was picked or posted.", channel.getName(), POST_CHANNEL_ID);
                return;
            }

            AdventMemory memory = new DbAdventMemory(postRepo, checkedRepo, today, slot.number());
            String text;
            AdventEngine.Outcome outcome = null;
            int day = today.getDayOfMonth();
            if (slot == CHRISTMAS) {
                text = christmasMessage();
                log.info("Advent Calendar: posting the Christmas message in #{} ({})", channel.getName(),
                        POST_CHANNEL_ID);
            } else {
                log.info("Advent Calendar: picking the {} for December {} (history year {}), to be posted in #{} ({})",
                        slot.name(), day, AdventEngine.yearFor(day, slot.number()), channel.getName(), POST_CHANNEL_ID);
                outcome = engineRunner.run(jda, day, slot.number(), memory);
                if (outcome == null) {
                    recordFailedRun(today, slot, "nothing could be evaluated, so nothing was posted");
                    return;
                }
                text = outcome.text();
            }

            // Reserve the slot BEFORE sending. (post date, slot) is unique, so if another run or bot instance got
            // here first this fails and we do not send a second post.
            try {
                memory.recordPosted(outcome != null ? outcome.toPostedMoment()
                        : new AdventMemory.PostedMoment(null, 0, 0, null));
            } catch (DataIntegrityViolationException e) {
                log.info("Advent Calendar: the {} for {} was already posted by another run, not posting again.",
                        slot.name(), today);
                return;
            }

            try {
                // Quotes never ping (a quoted "@everyone" stays plain text); only the Christmas message may ping
                // @everyone. No link/GIF previews either way.
                channel.sendMessage(text).setSuppressEmbeds(true)
                        .setAllowedMentions(slot == CHRISTMAS ? EnumSet.of(Message.MentionType.EVERYONE) : List.of())
                        .complete();
            } catch (Exception e) {
                // Nothing was posted, so release the slot and let the hourly retry try again.
                postRepo.deleteByPostDateAndSlot(today, slot.number());
                throw e;
            }
            if (outcome != null) {
                log.info("Advent Calendar: posted the {} for December {} (score {}{}): {}", slot.name(), day,
                        outcome.score(),
                        outcome.belowThreshold() ? ", below the bar, random pick from the top candidates" : "",
                        outcome.link());
            } else {
                log.info("Advent Calendar: posted the Christmas message. That's the calendar done for this year.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.error("Advent Calendar: failed to post the " + slot.name(), e);
            recordFailedRun(today, slot, "the run failed with " + e.getClass().getSimpleName());
        } finally {
            running.set(false);
        }
    }

    /**
     * The post to make now, or null. The Christmas message comes first once it is due, so a quote that is still
     * failing can't hold it up; after that, the earliest quote slot that is due, not posted and not given up on.
     */
    private Slot nextDueSlot(ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        List<Slot> candidates = new ArrayList<>();
        if (today.getDayOfMonth() == LAST_DAY) candidates.add(CHRISTMAS);
        candidates.addAll(QUOTE_SLOTS);
        for (Slot slot : candidates) {
            if (now.getHour() < slot.hour()) continue;
            if (failedRuns.getOrDefault(new SlotKey(today, slot.number()), 0) >= MAX_FAILED_RUNS_PER_DAY) continue;
            if (postRepo.existsByPostDateAndSlot(today, slot.number())) continue;
            return slot;
        }
        return null;
    }

    /**
     * The Christmas Day message, from src/main/resources/advent-calendar/christmas.md so it is easy to edit. It is
     * the one post allowed to ping @everyone.
     */
    static String christmasMessage() throws IOException {
        try (InputStream in = AdventService.class.getResourceAsStream("/advent-calendar/christmas.md")) {
            if (in == null) throw new IOException("advent-calendar/christmas.md is missing from the resources");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        }
    }

    /** Counts a run that posted nothing, and says clearly when it has used up the day's tries. */
    private void recordFailedRun(LocalDate today, Slot slot, String why) {
        int failures = failedRuns.merge(new SlotKey(today, slot.number()), 1, Integer::sum);
        if (failures >= MAX_FAILED_RUNS_PER_DAY) {
            log.error("Advent Calendar: {}: {} (failed run {} of {}). GIVING UP on it for today: it will not try again "
                    + "until the bot restarts. Fix the cause shown above first.", slot.name(), why, failures,
                    MAX_FAILED_RUNS_PER_DAY);
        } else {
            log.warn("Advent Calendar: {}: {} (failed run {} of {}). Will retry at the next hourly run.", slot.name(),
                    why, failures, MAX_FAILED_RUNS_PER_DAY);
        }
    }

    /**
     * Sends the algorithm's step-by-step trace to the log. Each trace line may start with a blank line (used to
     * space out the console output); drop that so every log entry starts with its own timestamp and text.
     */
    static Consumer<String> traceTo(Logger log) {
        return line -> log.info(line.replaceFirst("^\\n+", ""));
    }

    /** The real algorithm: Discord history, scored by the AI through OpenRouter. */
    private AdventEngine.Outcome runWithOpenRouter(JDA jda, int day, int slot, AdventMemory memory) throws Exception {
        if (OPENROUTER_API_KEY == null || OPENROUTER_API_KEY.isBlank()) {
            log.error("Advent Calendar: OPENROUTER_API_KEY is not set, so it can't pick a quote.");
            return null;
        }
        AdventEvaluator evaluator = new AdventEvaluator(AdventEvaluator.Backend.OPENROUTER, OPENROUTER_API_KEY,
                MODEL, AdventEngine.DEFAULT_THRESHOLD);
        jda.awaitReady();
        return new AdventEngine(new JdaChatHistory(jda), evaluator, memory,
                AdventEngine.Settings.daily(SOURCE_CHANNEL_IDS, day, slot), traceTo(log)).run();
    }
}
