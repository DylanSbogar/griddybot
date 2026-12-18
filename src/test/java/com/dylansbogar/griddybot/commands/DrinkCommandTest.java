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
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.AutoCompleteQuery;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction;
import net.dv8tion.jda.api.requests.restaction.interactions.AutoCompleteCallbackAction;
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DrinkCommandTest {

    @Test
    @SuppressWarnings("unchecked")
    void crackLogsDrinkAndRepliesPubliclyWithoutPinging() {
        DrinkService service = mock(DrinkService.class);
        SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
        User user = mock(User.class);
        OptionMapping drinkOption = mock(OptionMapping.class);
        ReplyCallbackAction deferral = mock(ReplyCallbackAction.class);
        InteractionHook hook = mock(InteractionHook.class);
        WebhookMessageCreateAction<Message> replyAction = mock(WebhookMessageCreateAction.class);

        when(event.getName()).thenReturn("crack");
        when(event.getUser()).thenReturn(user);
        when(user.getId()).thenReturn("123");
        when(user.getAsMention()).thenReturn("<@123>");
        when(event.getOption("drink")).thenReturn(drinkOption);
        when(drinkOption.getAsString()).thenReturn("pepsi");
        when(event.deferReply()).thenReturn(deferral);
        doAnswer(inv -> {
            Consumer<InteractionHook> cb = inv.getArgument(0);
            cb.accept(hook);
            return null;
        }).when(deferral).queue(any(Consumer.class), any(Consumer.class));

        when(service.crack("123", "pepsi"))
                .thenReturn(new CrackOutcome("Pepsi", 4, 2, 12, 10));
        when(hook.sendMessage(anyString())).thenReturn(replyAction);
        when(replyAction.setAllowedMentions(anyList())).thenReturn(replyAction);

        new DrinkCommand(service).onSlashCommandInteraction(event);

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(hook).sendMessage(captor.capture());
        verify(replyAction).setAllowedMentions(List.of());
        verify(replyAction).queue();

        assertThat(captor.getValue())
                .isEqualTo("<@123> cracked open a cold **Pepsi**! That's **#4** for you (2 today) • **12** cracked server-wide.");
    }

    @Test
    void crackWithInvalidDrinkRepliesEphemerallyWithoutDeferring() {
        DrinkService service = mock(DrinkService.class);
        SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
        OptionMapping drinkOption = mock(OptionMapping.class);
        ReplyCallbackAction replyAction = mock(ReplyCallbackAction.class);

        when(event.getName()).thenReturn("crack");
        when(event.getOption("drink")).thenReturn(drinkOption);
        when(drinkOption.getAsString()).thenReturn("   ");
        when(event.reply(anyString())).thenReturn(replyAction);
        when(replyAction.setEphemeral(true)).thenReturn(replyAction);
        when(replyAction.setAllowedMentions(anyList())).thenReturn(replyAction);

        new DrinkCommand(service).onSlashCommandInteraction(event);

        verify(event, never()).deferReply();
        verify(service, never()).crack(anyString(), anyString());
        verify(replyAction).setEphemeral(true);
        verify(replyAction).queue();
    }

    @Test
    void formatsCrackMessageVariantsCleanly() {
        assertThat(DrinkCommand.formatCrackMessage("<@1>", new CrackOutcome("Pepsi", 1, 1, 1, 1)))
                .isEqualTo("<@1> cracked open a cold **Pepsi**! That's **#1** for you (first on the server!).");

        assertThat(DrinkCommand.formatCrackMessage("<@1>", new CrackOutcome("Pepsi", 3, 1, 3, 5)))
                .isEqualTo("<@1> cracked open a cold **Pepsi**! That's **#3** for you.");

        assertThat(DrinkCommand.formatCrackMessage("<@1>", new CrackOutcome("Pepsi", 3, 2, 3, 5)))
                .isEqualTo("<@1> cracked open a cold **Pepsi**! That's **#3** for you (2 today).");

        assertThat(DrinkCommand.formatCrackMessage("<@1>", new CrackOutcome("Pepsi", 1, 1, 5, 1)))
                .isEqualTo("<@1> cracked open a cold **Pepsi**! That's **#1** for you • **5** cracked server-wide.");
    }

    @Test
    @SuppressWarnings("unchecked")
    void undoCrackRemovesLastEntry() {
        DrinkService service = mock(DrinkService.class);
        SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
        User user = mock(User.class);
        ReplyCallbackAction deferral = mock(ReplyCallbackAction.class);
        InteractionHook hook = mock(InteractionHook.class);
        WebhookMessageCreateAction<Message> replyAction = mock(WebhookMessageCreateAction.class);

        when(event.getName()).thenReturn("undocrack");
        when(event.getUser()).thenReturn(user);
        when(user.getId()).thenReturn("123");
        when(event.deferReply()).thenReturn(deferral);
        doAnswer(inv -> {
            Consumer<InteractionHook> cb = inv.getArgument(0);
            cb.accept(hook);
            return null;
        }).when(deferral).queue(any(Consumer.class), any(Consumer.class));
        when(service.undoLastCrack("123")).thenReturn(new UndoOutcome("Pepsi", 3));
        when(hook.sendMessage("Undid your last **Pepsi** crack. Your count is now **3**.")).thenReturn(replyAction);
        when(replyAction.setAllowedMentions(anyList())).thenReturn(replyAction);

        new DrinkCommand(service).onSlashCommandInteraction(event);

        verify(service).undoLastCrack("123");
        verify(replyAction).queue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void drinksCommandWithNoOptionsShowsOverviewEmbed() {
        DrinkService service = mock(DrinkService.class);
        SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
        User user = mock(User.class);
        ReplyCallbackAction deferral = mock(ReplyCallbackAction.class);
        InteractionHook hook = mock(InteractionHook.class);
        WebhookMessageCreateAction<Message> replyAction = mock(WebhookMessageCreateAction.class);

        when(event.getName()).thenReturn("drinks");
        when(event.getUser()).thenReturn(user);
        when(user.getId()).thenReturn("123");
        when(user.getEffectiveName()).thenReturn("Matthew");
        when(event.deferReply()).thenReturn(deferral);
        doAnswer(inv -> {
            Consumer<InteractionHook> cb = inv.getArgument(0);
            cb.accept(hook);
            return null;
        }).when(deferral).queue(any(Consumer.class), any(Consumer.class));

        when(service.getUserStats("123")).thenReturn(new UserDrinkStats(
                List.of(new DrinkCount("Pepsi", 4)), 4, 2));
        when(service.getServerOverview()).thenReturn(new ServerDrinkOverview(
                List.of(new DrinkCount("Pepsi", 10), new DrinkCount("VB", 3)),
                List.of(new UserCount("123", 4), new UserCount("456", 9)),
                13));
        when(hook.sendMessageEmbeds(any(MessageEmbed.class))).thenReturn(replyAction);
        when(replyAction.setAllowedMentions(anyList())).thenReturn(replyAction);

        new DrinkCommand(service).onSlashCommandInteraction(event);

        ArgumentCaptor<MessageEmbed> captor = ArgumentCaptor.forClass(MessageEmbed.class);
        verify(hook).sendMessageEmbeds(captor.capture());
        verify(replyAction).setAllowedMentions(List.of());
        verify(replyAction).queue();

        MessageEmbed embed = captor.getValue();
        assertThat(embed.getTitle()).isEqualTo("Cold Ones Counter");
        assertThat(embed.getFields()).hasSize(3);
        assertThat(embed.getFields().get(0).getName()).isEqualTo("Matthew's Drinks (4, 2 today)");
        assertThat(embed.getFields().get(0).getValue()).contains("**Pepsi** — 4");
        assertThat(embed.getFooter().getText()).isEqualTo("13 total drinks cracked server-wide");
    }

    @Test
    void buildsSpecificEmbedsForDrinkLeaderboardAndUserStats() {
        MessageEmbed drinkEmbed = DrinkCommand.buildDrinkLeaderboardEmbed(
                new DrinkLeaderboard("Pepsi", List.of(new UserCount("1", 5), new UserCount("2", 2)), 7));
        assertThat(drinkEmbed.getTitle()).isEqualTo("Pepsi Leaderboard");
        assertThat(drinkEmbed.getDescription()).contains("1. <@1> — **5**").contains("2. <@2> — **2**");
        assertThat(drinkEmbed.getFooter().getText()).isEqualTo("7 cracked server-wide");

        MessageEmbed emptyDrinkEmbed = DrinkCommand.buildDrinkLeaderboardEmbed(
                new DrinkLeaderboard("Fanta", List.of(), 0));
        assertThat(emptyDrinkEmbed.getDescription()).contains("Nobody has cracked **Fanta** yet");

        MessageEmbed userSpecific = DrinkCommand.buildUserSpecificDrinkEmbed(
                "Matthew", new UserSpecificDrinkStats("Pepsi", 4, 2, 12));
        assertThat(userSpecific.getTitle()).isEqualTo("Matthew — Pepsi");
        assertThat(userSpecific.getDescription())
                .contains("All-time: **4**")
                .contains("Today: **2**")
                .contains("Server total: **12**");
    }

    @Test
    void autocompletesDrinkNamesForCrackAndDrinks() {
        DrinkService service = mock(DrinkService.class);
        CommandAutoCompleteInteractionEvent event = mock(CommandAutoCompleteInteractionEvent.class);
        AutoCompleteQuery focused = mock(AutoCompleteQuery.class);
        AutoCompleteCallbackAction callback = mock(AutoCompleteCallbackAction.class);

        when(event.getName()).thenReturn("crack");
        when(event.getFocusedOption()).thenReturn(focused);
        when(focused.getName()).thenReturn("drink");
        when(focused.getValue()).thenReturn("pep");
        when(service.suggestDrinks("pep")).thenReturn(List.of("Pepsi Max", "Pepsi"));
        when(event.replyChoiceStrings(List.of("Pepsi Max", "Pepsi"))).thenReturn(callback);

        new DrinkCommand(service).onCommandAutoCompleteInteraction(event);

        verify(event).replyChoiceStrings(List.of("Pepsi Max", "Pepsi"));
        verify(callback).queue(any(), any());
    }

    @Test
    void ignoresUnrelatedCommands() {
        DrinkService service = mock(DrinkService.class);
        SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
        when(event.getName()).thenReturn("yen");

        new DrinkCommand(service).onSlashCommandInteraction(event);

        verify(event, never()).deferReply();
        verify(event, never()).reply(anyString());
    }
}
