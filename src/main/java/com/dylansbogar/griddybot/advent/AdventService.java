package com.dylansbogar.griddybot.advent;

import com.dylansbogar.griddybot.repositories.AdventCheckedWindowRepository;
import com.dylansbogar.griddybot.repositories.AdventPostRepository;
import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.Month;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The GTNH Advent Calendar: once a day in December, at 9am Melbourne time, post one quote from the server's history
 * to #actually-gtnh. The scheduling lives in BotConfig; the picking is AdventEngine; this class ties them to
 * Discord and Postgres.
 *
 * Time zone: everything uses Australia/Melbourne, so daylight saving is handled by the zone rules (December is
 * AEDT, UTC+11). Outside December nothing happens.
 *
 * Posting at most once a day, even across restarts and hourly retries: the day is reserved in the database (unique
 * post date) BEFORE the message is sent. A restart, a retry, a database hiccup after sending, or a second bot
 * instance can therefore never post a second time. If sending fails, the reservation is released so it can retry.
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

    private static final int POST_HOUR = 9;

    /** Runs the algorithm for a December day. A seam so tests can replace the AI and Discord parts. */
    @FunctionalInterface
    interface EngineRunner {
        AdventEngine.Outcome run(JDA jda, int day, AdventMemory memory) throws Exception;
    }

    private final AdventPostRepository postRepo;
    private final AdventCheckedWindowRepository checkedRepo;
    private final Clock clock;
    private final EngineRunner engineRunner;

    private final AtomicBoolean running = new AtomicBoolean(false);

    /**
     * Runs that picked nothing, per day. It retries hourly, but not forever: after MAX_FAILED_RUNS_PER_DAY it stops for
     * the day, so a broken AI key or provider can't keep spending calls until 8pm, or on every restart loop. Kept in
     * memory, so restarting the bot gives it a fresh set of tries once someone has fixed the cause.
     */
    static final int MAX_FAILED_RUNS_PER_DAY = 4;
    private final Map<LocalDate, Integer> failedRuns = new ConcurrentHashMap<>();

    @Autowired
    public AdventService(AdventPostRepository postRepo, AdventCheckedWindowRepository checkedRepo) {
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
        log.info("Advent Calendar: posts at {}am Melbourne time (now {}, zone {}) in December only, to channel {}; "
                        + "model {}; OPENROUTER_API_KEY {}; reading from channels {}; already posted today: {}",
                POST_HOUR, now.toLocalDateTime(), now.getZone(), POST_CHANNEL_ID, MODEL,
                OPENROUTER_API_KEY == null || OPENROUTER_API_KEY.isBlank() ? "NOT SET" : "set",
                SOURCE_CHANNEL_IDS, postRepo.existsByPostDate(now.toLocalDate()));
    }

    /**
     * Posts today's quote if it is December, it is 9am or later in Melbourne, and today has not been posted yet.
     * Safe to call as often as you like (it is called hourly from 9am as a retry, and once at startup): it does
     * nothing when there is nothing to do.
     */
    public void postToday(JDA jda) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        if (now.getMonth() != Month.DECEMBER) {
            log.debug("Advent Calendar: not December in Melbourne ({}), nothing to do.", now.toLocalDate());
            return;
        }
        if (now.getHour() < POST_HOUR) {
            log.debug("Advent Calendar: it is {} in Melbourne, before {}am, nothing to do yet.", now.toLocalTime(), POST_HOUR);
            return;
        }

        LocalDate today = now.toLocalDate();
        if (postRepo.existsByPostDate(today)) { // already posted today, e.g. the bot restarted
            log.debug("Advent Calendar: {} is already posted, nothing to do.", today);
            return;
        }
        if (failedRuns.getOrDefault(today, 0) >= MAX_FAILED_RUNS_PER_DAY) {
            log.debug("Advent Calendar: gave up for {} after {} failed runs, not trying again until a restart.", today,
                    MAX_FAILED_RUNS_PER_DAY);
            return;
        }
        if (!running.compareAndSet(false, true)) { // a run is already in progress
            log.debug("Advent Calendar: a run is already in progress, skipping this tick.");
            return;
        }

        try {
            if (postRepo.existsByPostDate(today)) return;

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

            int day = today.getDayOfMonth();
            log.info("Advent Calendar: picking the post for December {} (history year {}), to be posted in #{} ({})",
                    day, AdventEngine.yearForDay(day), channel.getName(), POST_CHANNEL_ID);
            AdventMemory memory = new DbAdventMemory(postRepo, checkedRepo, today);
            AdventEngine.Outcome outcome = engineRunner.run(jda, day, memory);
            if (outcome == null) {
                recordFailedRun(today, "nothing could be evaluated, so nothing was posted");
                return;
            }

            // Reserve today BEFORE sending. The post date is unique, so if another run or bot instance got here
            // first this fails and we do not send a second post.
            try {
                memory.recordPosted(outcome.toPostedMoment());
            } catch (DataIntegrityViolationException e) {
                log.info("Advent Calendar: today was already posted by another run, not posting again.");
                return;
            }

            try {
                // No pings (a quoted "@everyone" stays plain text) and no link/GIF previews under the quote.
                channel.sendMessage(outcome.text()).setSuppressEmbeds(true).setAllowedMentions(List.of()).complete();
            } catch (Exception e) {
                // Nothing was posted, so release the day and let the hourly retry try again.
                postRepo.deleteByPostDate(today);
                throw e;
            }
            log.info("Advent Calendar: posted for December {} (score {}{}): {}", day, outcome.score(),
                    outcome.belowThreshold() ? ", below the bar, random pick from the top candidates" : "",
                    outcome.link());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.error("Advent Calendar: failed to post", e);
            recordFailedRun(today, "the run failed with " + e.getClass().getSimpleName());
        } finally {
            running.set(false);
        }
    }

    /** Counts a run that posted nothing, and says clearly when it has used up the day's tries. */
    private void recordFailedRun(LocalDate today, String why) {
        int failures = failedRuns.merge(today, 1, Integer::sum);
        if (failures >= MAX_FAILED_RUNS_PER_DAY) {
            log.error("Advent Calendar: {} (failed run {} of {}). GIVING UP for today: it will not try again until the "
                    + "bot restarts. Fix the cause shown above first.", why, failures, MAX_FAILED_RUNS_PER_DAY);
        } else {
            log.warn("Advent Calendar: {} (failed run {} of {}). Will retry at the next hourly run.", why, failures,
                    MAX_FAILED_RUNS_PER_DAY);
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
    private AdventEngine.Outcome runWithOpenRouter(JDA jda, int day, AdventMemory memory) throws Exception {
        if (OPENROUTER_API_KEY == null || OPENROUTER_API_KEY.isBlank()) {
            log.error("Advent Calendar: OPENROUTER_API_KEY is not set, so it can't pick a quote.");
            return null;
        }
        AdventEvaluator evaluator = new AdventEvaluator(AdventEvaluator.Backend.OPENROUTER, OPENROUTER_API_KEY,
                MODEL, AdventEngine.DEFAULT_THRESHOLD);
        jda.awaitReady();
        return new AdventEngine(new JdaChatHistory(jda), evaluator, memory,
                AdventEngine.Settings.daily(SOURCE_CHANNEL_IDS, day), traceTo(log)).run();
    }
}
