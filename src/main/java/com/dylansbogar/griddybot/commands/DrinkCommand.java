package com.dylansbogar.griddybot.commands;

import com.dylansbogar.griddybot.utils.DrinkService;
import com.dylansbogar.griddybot.utils.DrinkService.CrackOutcome;
import com.dylansbogar.griddybot.utils.DrinkService.DrinkCount;
import com.dylansbogar.griddybot.utils.DrinkService.DrinkLeaderboard;
import com.dylansbogar.griddybot.utils.DrinkService.ServerDrinkOverview;
import com.dylansbogar.griddybot.utils.DrinkService.UndoOutcome;
import com.dylansbogar.griddybot.utils.DrinkService.UserCount;
import com.dylansbogar.griddybot.utils.DrinkService.UserDrinkStats;
import com.dylansbogar.griddybot.utils.DrinkService.UserSpecificDrinkStats;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;

import java.awt.Color;
import java.util.List;

@Slf4j
@RequiredArgsConstructor
public class DrinkCommand extends ListenerAdapter {
    private static final Color COLD_ONE_COLOR = new Color(0x38BDF8);
    private static final int OVERVIEW_DRINKS_LIMIT = 10;
    private static final int OVERVIEW_DRINKERS_LIMIT = 5;
    private static final int DETAIL_LIST_LIMIT = 20;

    private final DrinkService drinkService;

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        switch (event.getName()) {
            case "crack" -> handleCrack(event);
            case "drinks" -> handleDrinks(event);
            case "undocrack" -> handleUndoCrack(event);
            default -> {
            }
        }
    }

    @Override
    public void onCommandAutoCompleteInteraction(CommandAutoCompleteInteractionEvent event) {
        String command = event.getName();
        if (!"crack".equals(command) && !"drinks".equals(command)) {
            return;
        }
        if (!"drink".equals(event.getFocusedOption().getName())) {
            return;
        }
        try {
            List<String> suggestions = drinkService.suggestDrinks(event.getFocusedOption().getValue());
            event.replyChoiceStrings(suggestions).queue(
                    null,
                    err -> log.debug("Failed to send drink autocomplete suggestions: {}", err.getMessage())
            );
        } catch (Exception e) {
            log.warn("Error fetching drink autocomplete suggestions", e);
        }
    }

    private void handleCrack(SlashCommandInteractionEvent event) {
        String rawDrink = optionString(event, "drink");
        try {
            DrinkService.validateAndCleanName(rawDrink);
        } catch (IllegalArgumentException e) {
            event.reply(e.getMessage()).setEphemeral(true).setAllowedMentions(List.of()).queue();
            return;
        }

        String userId = event.getUser().getId();
        String userMention = event.getUser().getAsMention();
        event.deferReply().queue(
                hook -> {
                    try {
                        CrackOutcome outcome = drinkService.crack(userId, rawDrink);
                        hook.sendMessage(formatCrackMessage(userMention, outcome))
                                .setAllowedMentions(List.of())
                                .queue();
                    } catch (IllegalArgumentException e) {
                        hook.sendMessage(e.getMessage()).setAllowedMentions(List.of()).queue();
                    } catch (Exception e) {
                        log.warn("Unexpected error handling /crack", e);
                        hook.sendMessage("Couldn't log that cold one right now. Try again in a sec.")
                                .setAllowedMentions(List.of())
                                .queue();
                    }
                },
                err -> log.warn("Failed to defer /crack reply: {}", err.getMessage())
        );
    }

    private void handleUndoCrack(SlashCommandInteractionEvent event) {
        String userId = event.getUser().getId();
        event.deferReply().queue(
                hook -> {
                    try {
                        UndoOutcome outcome = drinkService.undoLastCrack(userId);
                        hook.sendMessage(formatUndoMessage(outcome))
                                .setAllowedMentions(List.of())
                                .queue();
                    } catch (IllegalArgumentException e) {
                        hook.sendMessage(e.getMessage()).setAllowedMentions(List.of()).queue();
                    } catch (Exception e) {
                        log.warn("Unexpected error handling /undocrack", e);
                        hook.sendMessage("Couldn't undo your last drink right now. Try again in a sec.")
                                .setAllowedMentions(List.of())
                                .queue();
                    }
                },
                err -> log.warn("Failed to defer /undocrack reply: {}", err.getMessage())
        );
    }

    private void handleDrinks(SlashCommandInteractionEvent event) {
        String rawDrink = optionString(event, "drink");
        OptionMapping userOption = event.getOption("user");
        User targetUser = userOption != null ? userOption.getAsUser() : null;

        if (!rawDrink.isBlank()) {
            try {
                DrinkService.validateAndCleanName(rawDrink);
            } catch (IllegalArgumentException e) {
                event.reply(e.getMessage()).setEphemeral(true).setAllowedMentions(List.of()).queue();
                return;
            }
        }

        User requester = event.getUser();
        event.deferReply().queue(
                hook -> {
                    try {
                        MessageEmbed embed;
                        if (!rawDrink.isBlank() && targetUser != null) {
                            UserSpecificDrinkStats stats = drinkService.getUserDrinkStats(targetUser.getId(), rawDrink);
                            embed = buildUserSpecificDrinkEmbed(targetUser.getEffectiveName(), stats);
                        } else if (!rawDrink.isBlank()) {
                            DrinkLeaderboard leaderboard = drinkService.getDrinkLeaderboard(rawDrink);
                            embed = buildDrinkLeaderboardEmbed(leaderboard);
                        } else if (targetUser != null) {
                            UserDrinkStats stats = drinkService.getUserStats(targetUser.getId());
                            embed = buildUserStatsEmbed(targetUser.getEffectiveName(), stats);
                        } else {
                            UserDrinkStats userStats = drinkService.getUserStats(requester.getId());
                            ServerDrinkOverview overview = drinkService.getServerOverview();
                            embed = buildOverviewEmbed(requester.getEffectiveName(), userStats, overview);
                        }
                        hook.sendMessageEmbeds(embed).setAllowedMentions(List.of()).queue();
                    } catch (IllegalArgumentException e) {
                        hook.sendMessage(e.getMessage()).setAllowedMentions(List.of()).queue();
                    } catch (Exception e) {
                        log.warn("Unexpected error handling /drinks", e);
                        hook.sendMessage("Couldn't load drink stats right now. Try again in a sec.")
                                .setAllowedMentions(List.of())
                                .queue();
                    }
                },
                err -> log.warn("Failed to defer /drinks reply: {}", err.getMessage())
        );
    }

    static String formatCrackMessage(String userMention, CrackOutcome outcome) {
        StringBuilder message = new StringBuilder();
        message.append(userMention)
                .append(" cracked open a cold **")
                .append(outcome.drinkName())
                .append("**! That's **#")
                .append(outcome.userDrinkTotal())
                .append("** for you");

        if (outcome.userDrinkToday() > 1) {
            message.append(" (").append(outcome.userDrinkToday()).append(" today)");
        }

        if (outcome.serverDrinkTotal() == 1) {
            message.append(" (first on the server!).");
        } else if (outcome.serverDrinkTotal() > outcome.userDrinkTotal()) {
            message.append(" • **").append(outcome.serverDrinkTotal()).append("** cracked server-wide.");
        } else {
            message.append(".");
        }
        return message.toString();
    }

    static String formatUndoMessage(UndoOutcome outcome) {
        return "Undid your last **" + outcome.drinkName() + "** crack. Your count is now **"
                + outcome.remainingUserDrinkTotal() + "**.";
    }

    static MessageEmbed buildOverviewEmbed(String requesterName, UserDrinkStats userStats, ServerDrinkOverview overview) {
        EmbedBuilder embed = new EmbedBuilder()
                .setColor(COLD_ONE_COLOR)
                .setTitle("Cold Ones Counter");

        if (overview.totalCracks() == 0) {
            embed.setDescription("No drinks have been cracked yet! Be the first with `/crack <drink>`.");
            return embed.build();
        }

        String yourDrinksText = userStats.drinks().isEmpty()
                ? "None yet — use `/crack <drink>` to log one!"
                : formatDrinkList(userStats.drinks(), OVERVIEW_DRINKS_LIMIT);
        String yourHeader = requesterName + "'s Drinks (" + userStats.totalAllTime()
                + (userStats.totalToday() > 0 ? ", " + userStats.totalToday() + " today" : "") + ")";
        embed.addField(truncate(yourHeader, MessageEmbed.TITLE_MAX_LENGTH), yourDrinksText, false);

        embed.addField("Server Top Drinks", formatDrinkList(overview.topDrinks(), OVERVIEW_DRINKS_LIMIT), true);
        embed.addField("Top Drinkers", formatUserList(overview.topDrinkers(), OVERVIEW_DRINKERS_LIMIT), true);

        embed.setFooter(overview.totalCracks() + " total " + pluralize(overview.totalCracks(), "drink", "drinks")
                + " cracked server-wide");
        return embed.build();
    }

    static MessageEmbed buildUserStatsEmbed(String targetName, UserDrinkStats stats) {
        EmbedBuilder embed = new EmbedBuilder()
                .setColor(COLD_ONE_COLOR)
                .setTitle(truncate(targetName + "'s Drink Counter", MessageEmbed.TITLE_MAX_LENGTH));

        if (stats.drinks().isEmpty()) {
            embed.setDescription(targetName + " hasn't cracked any drinks yet.");
            return embed.build();
        }

        embed.setDescription(formatDrinkList(stats.drinks(), DETAIL_LIST_LIMIT));
        String footer = stats.totalAllTime() + " total " + pluralize(stats.totalAllTime(), "drink", "drinks")
                + (stats.totalToday() > 0 ? " • " + stats.totalToday() + " today" : "");
        embed.setFooter(footer);
        return embed.build();
    }

    static MessageEmbed buildDrinkLeaderboardEmbed(DrinkLeaderboard leaderboard) {
        EmbedBuilder embed = new EmbedBuilder()
                .setColor(COLD_ONE_COLOR)
                .setTitle(truncate(leaderboard.drinkName() + " Leaderboard", MessageEmbed.TITLE_MAX_LENGTH));

        if (leaderboard.leaders().isEmpty()) {
            embed.setDescription("Nobody has cracked **" + leaderboard.drinkName() + "** yet. Be the first with `/crack`!");
            return embed.build();
        }

        embed.setDescription(formatUserList(leaderboard.leaders(), DETAIL_LIST_LIMIT));
        embed.setFooter(leaderboard.serverTotal() + " cracked server-wide");
        return embed.build();
    }

    static MessageEmbed buildUserSpecificDrinkEmbed(String targetName, UserSpecificDrinkStats stats) {
        EmbedBuilder embed = new EmbedBuilder()
                .setColor(COLD_ONE_COLOR)
                .setTitle(truncate(targetName + " — " + stats.drinkName(), MessageEmbed.TITLE_MAX_LENGTH));

        if (stats.userTotal() == 0) {
            String desc = targetName + " hasn't cracked any **" + stats.drinkName() + "** yet.";
            if (stats.serverTotal() > 0) {
                desc += "\nServer total: **" + stats.serverTotal() + "**.";
            }
            embed.setDescription(desc);
            return embed.build();
        }

        StringBuilder desc = new StringBuilder();
        desc.append("All-time: **").append(stats.userTotal()).append("**");
        if (stats.userToday() > 0) {
            desc.append("\nToday: **").append(stats.userToday()).append("**");
        }
        desc.append("\nServer total: **").append(stats.serverTotal()).append("**");
        embed.setDescription(desc.toString());
        return embed.build();
    }

    private static String formatDrinkList(List<DrinkCount> drinks, int limit) {
        StringBuilder sb = new StringBuilder();
        int shown = Math.min(drinks.size(), limit);
        for (int i = 0; i < shown; i++) {
            DrinkCount item = drinks.get(i);
            String line = (i + 1) + ". **" + item.drinkName() + "** — " + item.count();
            if (!appendLineWithinLimit(sb, line, MessageEmbed.VALUE_MAX_LENGTH - 32)) {
                shown = i;
                break;
            }
        }
        int remaining = drinks.size() - shown;
        if (remaining > 0) {
            sb.append("\n*…and ").append(remaining).append(" more*");
        }
        return sb.toString();
    }

    private static String formatUserList(List<UserCount> users, int limit) {
        StringBuilder sb = new StringBuilder();
        int shown = Math.min(users.size(), limit);
        for (int i = 0; i < shown; i++) {
            UserCount item = users.get(i);
            String line = (i + 1) + ". <@" + item.userId() + "> — **" + item.count() + "**";
            if (!appendLineWithinLimit(sb, line, MessageEmbed.VALUE_MAX_LENGTH - 32)) {
                shown = i;
                break;
            }
        }
        int remaining = users.size() - shown;
        if (remaining > 0) {
            sb.append("\n*…and ").append(remaining).append(" more*");
        }
        return sb.toString();
    }

    private static boolean appendLineWithinLimit(StringBuilder sb, String line, int maxLen) {
        int extra = sb.isEmpty() ? line.length() : line.length() + 1;
        if (sb.length() + extra > maxLen) {
            return false;
        }
        if (!sb.isEmpty()) {
            sb.append('\n');
        }
        sb.append(line);
        return true;
    }

    private static String optionString(SlashCommandInteractionEvent event, String name) {
        OptionMapping option = event.getOption(name);
        return option == null ? "" : option.getAsString();
    }

    private static String pluralize(long count, String singular, String plural) {
        return count == 1 ? singular : plural;
    }

    private static String truncate(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength - 1) + "…";
    }
}
