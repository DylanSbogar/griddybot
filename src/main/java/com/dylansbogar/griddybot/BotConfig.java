package com.dylansbogar.griddybot;

import com.dylansbogar.griddybot.advent.AdventService;
import com.dylansbogar.griddybot.commands.*;
import com.dylansbogar.griddybot.entities.Reminder;
import com.dylansbogar.griddybot.repositories.*;
import com.dylansbogar.griddybot.utils.*;
import com.dylansbogar.griddybot.utils.ozbargain.Deal;
import lombok.RequiredArgsConstructor;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.requests.GatewayIntent;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@Configuration
@RequiredArgsConstructor
public class BotConfig {
    private static final String BOT_TOKEN = System.getenv("BOT_TOKEN");
    private static final String CHANNEL_ID = System.getenv("CHANNEL_ID");
    private static final int MIN_UPVOTES = 5;
    private static final double MIN_UPVOTES_PER_MINUTE = 1.0;

    private final DaylistRepository daylistRepo;
    private final DaylistDescriptionRepository daylistDescriptionRepo;
    private final EmoteRepository emoteRepo;
    private final YenService yenService;
    private final ReminderRepository reminderRepo;
    private final OzbargainService ozbargainService;
    private final DealHistoryRepository dealHistoryRepo;
    private final LastServerRepository lastServerRepo;
    private final OpenRouterService openRouterService;
    private final ConversationService conversationService;
    private final DailyService dailyService;
    private final AdventService adventService;
    private final TldrService tldrService;
    private final DrinkService drinkService;

    private JDA api;

    @Bean
    JDA jda() {
        final JDABuilder builder = JDABuilder.createDefault(BOT_TOKEN,
                EnumSet.of(
                        GatewayIntent.MESSAGE_CONTENT,
                        GatewayIntent.GUILD_MESSAGES,
                        GatewayIntent.DIRECT_MESSAGES
                ));
        this.api = builder.build();

        // Each command class is defined here.
        api.addEventListener(
                new MessageListener(dealHistoryRepo, openRouterService, conversationService),
                new ModelCommand(openRouterService),
                new LastServerCommand(lastServerRepo),
                new HistoryCommand(conversationService),
                new CoinflipCommand(),
                new DaylistCommand(daylistRepo, daylistDescriptionRepo),
                new EmoteCommand(emoteRepo),
                new MinecraftCommand(),
                new YenCommand(yenService),
                new RemindMeCommand(reminderRepo),
                new DailyCommand(dailyService),
                new TldrCommand(tldrService),
                new DrinkCommand(drinkService),
                new PrettySureCommand());

        // The text-content of each slash command, which shows to the user upon typing.
        api.updateCommands().addCommands(
                Commands.slash("prettysure", "Are you sure?"),
                Commands.slash("coinflip", "Flip a coin!"),
                Commands.slash("daylist", "Add your current daylist and track your moods.")
                        .addOption(OptionType.STRING, "daylist", "The daylist", true),
                // .addOption(OptionType.ATTACHMENT, "file", "Image of the daylist."),
                Commands.slash("emote", "Retrieve your favourite 7TV emotes.")
                        .addOption(OptionType.STRING, "emote", "The name of the emote.", true)
                        .addOption(OptionType.BOOLEAN, "refetch", "Whether to refetch an emote with the desired name.", false)
                        .addOption(OptionType.STRING, "override", "The custom URL to override with", false),
                Commands.slash("minecraft", "Get the status of any Minecraft server.")
                        .addOption(OptionType.STRING, "server", "The URL of the server.", true),
                Commands.slash("undodaylist", "Undo your most recent daylist."),
                Commands.slash("yen", "Gets the current conversion rate of $1 AUD to JPY."),
                Commands.slash("remindme", "Sets a reminder for a specific date.")
                        .addOption(OptionType.STRING, "date", "The date you wish to be reminded, in dd/mm/yyyy format.", true)
                        .addOption(OptionType.STRING, "message", "The message you wish to remind yourself.", true),
                Commands.slash("model", "Set the AI model used by the bot.")
                        .addOption(OptionType.STRING, "model_id", "The OpenRouter model ID (e.g. minimax/minimax-m2.7).", true),
                Commands.slash("setlastserver", "Set the date and description of the last server.")
                        .addOption(OptionType.STRING, "date", "The date in DD/MM/YY format.", true)
                        .addOption(OptionType.STRING, "description", "Description of the server.", true),
                Commands.slash("lastserver", "See how many days it's been since the last server."),
                Commands.slash("history", "Show the AI conversation summary for this channel."),
                Commands.slash("leaderboard", "Show the social credit leaderboard."),
                Commands.slash("daily", "Save a copied daily game result.")
                        .addOption(OptionType.STRING, "result", "Paste the complete copied result.", true),
                Commands.slash("brag", "Post your saved daily results from today.")
                        .addOption(OptionType.STRING, "name", "Only post today's result for this game.", false),
                Commands.slash("registerdaily", "Register a daily game from an example result.")
                        .addOption(OptionType.STRING, "name", "Game name appearing in the result or link.", true)
                        .addOption(OptionType.STRING, "url", "HTTPS link to play the game.", true)
                        .addOption(OptionType.STRING, "resultexample", "Paste an example copied result.", true),
                Commands.slash("unregisterdaily", "Unregister a game while keeping its saved results.")
                        .addOption(OptionType.STRING, "name", "Registered game name.", true),
                Commands.slash("addmydaily", "Add a game to your daily list.")
                        .addOption(OptionType.STRING, "name", "Registered game name.", true),
                Commands.slash("removemydaily", "Remove a game from your daily list.")
                        .addOption(OptionType.STRING, "name", "Registered game name.", true),
                Commands.slash("dailies", "Show the games you have left to do today."),
                Commands.slash("d", "Shortcut for /dailies."),
                Commands.slash("randomdaily", "Pick a random unfinished game from your list."),
                Commands.slash("listalldailies", "Show all registered daily games."),
                Commands.slash("tldr", "Summarize a link (Twitter/X, YouTube, articles) or pasted text.")
                        .addOption(OptionType.STRING, "content", "A link or text to summarize.", true),
                Commands.slash("crack", "Crack open a cold one and bump your drink counter.")
                        .addOption(OptionType.STRING, "drink", "The drink you're cracking open (e.g. Pepsi).", true, true),
                Commands.slash("drinks", "View drink counters and leaderboards.")
                        .addOption(OptionType.STRING, "drink", "Filter by a specific drink.", false, true)
                        .addOption(OptionType.USER, "user", "View a specific user's drink counter.", false),
                Commands.slash("undocrack", "Undo your most recent drink crack.")
        ).queue();

        return api;
    }

    @Scheduled(cron = "0 0 9 * * *")
    public void checkReminders() {
        if (api != null) {
            System.out.println("Checking for any reminders...");
            // Grab today's date in the dd/MM/yyyy format.
            LocalDate today = LocalDate.now();
            DateTimeFormatter formatter = DateTimeFormatter.ofPattern("dd/MM/yyyy");
            String formattedDate = today.format(formatter);
            System.out.println("Today's date: " + formattedDate);

            List<Reminder> reminders = reminderRepo.findAll();
            for (Reminder rem : reminders) {
                if (rem.getDate().equals(formattedDate)) {
                    // Reply to the original message.
                    api.getTextChannelById(CHANNEL_ID)
                            .retrieveMessageById(rem.getMessageId()).queue(msg ->
                                    msg.reply(String.format("<@%s> %s", rem.getUserId(), rem.getMessage())).queue());

                    // Delete the reminder once it's been sent out.
                    reminderRepo.deleteById(rem.getId());
                }
            }
        }
    }

    /**
     * The GTNH Advent Calendar, 1-25 December: quotes at 9am and 12pm Melbourne time, and a Christmas message at 6pm
     * on the 25th. Melbourne's daylight saving is handled by the zone (December is AEDT). The hourly ticks from 9am
     * to 8pm both post each one when its time comes and retry it if it failed (a tick does nothing once everything due
     * is posted); it also runs once at startup in case the bot was down. It runs off the scheduler thread because
     * picking a quote takes minutes and would otherwise delay the other scheduled jobs.
     */
    @Scheduled(cron = "0 0 9-20 * * *", zone = "Australia/Melbourne")
    public void postAdventCalendar() {
        runAdventAsync();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void catchUpAdventCalendar() {
        adventService.logStartup();
        runAdventAsync();
    }

    private void runAdventAsync() {
        if (api != null) {
            CompletableFuture.runAsync(() -> adventService.postToday(api));
        }
    }

    @Scheduled(cron = "0 */5 * * * *")
    public void checkOzb() {
        if (api != null) {
            Map<String, Deal> newDealsMap = ozbargainService.fetchDeals();
            for (Deal deal : newDealsMap.values()) {
                double minsSinceDealPosted = Duration.between(deal.getPubDate(), ZonedDateTime.now()).toMinutes();
                if (((double) deal.getVotesPos() / minsSinceDealPosted > MIN_UPVOTES_PER_MINUTE) && deal.getVotesPos() >= MIN_UPVOTES) {
                    if (ozbargainService.canPostDeal(deal)) {
                        api.getTextChannelById(CHANNEL_ID)
                                .sendMessageEmbeds(ozbargainService.buildOzBargainEmbed(deal).build()).queue();
                    }
                }
            }
        }
    }
}
