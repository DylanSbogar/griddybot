package com.dylansbogar.griddybot.debug;

import com.dylansbogar.griddybot.advent.AdventEngine;
import com.dylansbogar.griddybot.advent.AdventEvaluator;
import com.dylansbogar.griddybot.advent.AdventMemory;
import com.dylansbogar.griddybot.advent.JdaChatHistory;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.requests.GatewayIntent;

import java.util.Arrays;
import java.util.List;

/**
 * Standalone debug runner (no Spring, no database) for the GTNH Advent Calendar. It runs the same AdventEngine as the
 * live bot, but prints every decision to the terminal and never posts to Discord, so we can see what to tweak.
 *
 * Run via scripts/debug-timecapsule.ps1. Needs BOT_TOKEN (and an AI key unless --no-ai).
 */
public class TimeCapsuleDebug {

    private static final String DEFAULT_OPENROUTER_MODEL = "anthropic/claude-haiku-5.5"; // same default as the live bot
    // Anthropic-specific default, purely for the personal use of the developer who has Anthropic API credits.
    private static final String DEFAULT_ANTHROPIC_MODEL = "claude-haiku-5-5";

    private record Options(String channelId, Integer year, Integer day, int attempts, Integer windows, double threshold,
                           double multiBonus, AdventEvaluator.Backend backend, String model, Long seed, boolean noAi,
                           boolean showRaw, boolean rejectFlagged, boolean record) {

        static Options parse(String[] args) {
            String channelId = null;
            Integer year = null;
            Integer day = null;
            int attempts = AdventEngine.DEFAULT_ATTEMPTS;
            Integer windows = null; // null = automatic: 3, or 4 when 2+ channels are in range
            double threshold = AdventEngine.DEFAULT_THRESHOLD;
            double multiBonus = AdventEngine.DEFAULT_MULTI_BONUS;
            // Default backend is Anthropic purely because the developer running this has Anthropic API credits.
            AdventEvaluator.Backend backend = AdventEvaluator.Backend.ANTHROPIC;
            String model = System.getenv("TIMECAPSULE_MODEL");
            Long seed = null;
            boolean noAi = false, showRaw = false, rejectFlagged = false, record = false;
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--backend" -> backend = AdventEvaluator.Backend.valueOf(args[++i].toUpperCase());
                    case "--year" -> year = Integer.parseInt(args[++i]);
                    case "--day" -> day = Integer.parseInt(args[++i]);
                    case "--attempts" -> attempts = Integer.parseInt(args[++i]);
                    case "--windows" -> windows = Integer.parseInt(args[++i]);
                    case "--threshold" -> threshold = Double.parseDouble(args[++i]);
                    case "--multi-bonus" -> multiBonus = Double.parseDouble(args[++i]);
                    case "--model" -> model = args[++i];
                    case "--seed" -> seed = Long.parseLong(args[++i]);
                    case "--no-ai" -> noAi = true;
                    case "--show-raw" -> showRaw = true;
                    case "--reject-flagged" -> rejectFlagged = true;
                    case "--record" -> record = true;
                    default -> channelId = args[i];
                }
            }
            if (channelId == null) {
                System.err.println("Usage: TimeCapsuleDebug <channelId[,channelId]> [--backend anthropic|openrouter] "
                        + "[--year Y | --day D] [--attempts 3] [--windows N (default 3, or 4 when 2+ channels are in range)] "
                        + "[--threshold 7] [--model id] [--seed N] [--no-ai] [--show-raw] [--reject-flagged] [--record]");
                System.exit(1);
            }
            if (day != null && (day < 1 || day > 31)) {
                System.err.println("--day must be 1-31");
                System.exit(1);
            }
            if (day != null && year == null) year = AdventEngine.yearForDay(day);
            if (model == null || model.isBlank()) {
                model = backend == AdventEvaluator.Backend.ANTHROPIC ? DEFAULT_ANTHROPIC_MODEL : DEFAULT_OPENROUTER_MODEL;
            }
            return new Options(channelId, year, day, attempts, windows, threshold, multiBonus, backend, model, seed,
                    noAi, showRaw, rejectFlagged, record);
        }
    }

    public static void main(String[] args) throws Exception {
        Options opt = Options.parse(args);
        String token = System.getenv("BOT_TOKEN");
        if (token == null || token.isBlank()) {
            System.err.println("BOT_TOKEN not set.");
            System.exit(1);
        }
        // ANTHROPIC_API_KEY is purely for the personal use of the developer who has Anthropic API credits.
        String keyVar = opt.backend() == AdventEvaluator.Backend.ANTHROPIC ? "ANTHROPIC_API_KEY" : "OPENROUTER_API_KEY";
        String aiKey = System.getenv(keyVar);
        if (!opt.noAi() && (aiKey == null || aiKey.isBlank() || aiKey.startsWith("INSERT_"))) {
            System.err.println(keyVar + " not set (or still the placeholder). Use --no-ai to skip the evaluator.");
            System.exit(1);
        }

        JDA jda = JDABuilder.createLight(token, GatewayIntent.GUILD_MESSAGES, GatewayIntent.MESSAGE_CONTENT)
                .build()
                .awaitReady();
        try {
            AdventEvaluator evaluator = opt.noAi() ? null
                    : new AdventEvaluator(opt.backend(), aiKey, opt.model(), opt.threshold());
            AdventMemory memory = new FileAdventMemory(opt.record());
            List<String> channelIds = Arrays.stream(opt.channelId().split("[,\\s]+")).filter(s -> !s.isBlank()).toList();
            AdventEngine.Settings settings = new AdventEngine.Settings(channelIds, opt.year(), opt.day(),
                    opt.attempts(), opt.windows(), opt.threshold(), opt.multiBonus(), opt.rejectFlagged(),
                    opt.showRaw(), opt.seed());

            System.out.println("Memory writes: " + (opt.record()
                    ? "ON (--record): checked windows and the winner will be remembered"
                    : "OFF (use --record to remember this run)"));
            AdventEngine.Outcome outcome = new AdventEngine(new JdaChatHistory(jda), evaluator, memory, settings,
                    System.out::println).run();

            if (outcome != null) memory.recordPosted(outcome.toPostedMoment());
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            jda.shutdownNow();
        }
    }
}
