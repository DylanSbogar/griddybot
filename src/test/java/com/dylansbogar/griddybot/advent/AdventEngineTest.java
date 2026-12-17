package com.dylansbogar.griddybot.advent;

import com.dylansbogar.griddybot.advent.AdventEvaluator.Ranking;
import com.dylansbogar.griddybot.advent.AdventMemory.CheckedSpan;
import com.dylansbogar.griddybot.advent.AdventMemory.PostedMoment;
import com.dylansbogar.griddybot.advent.AdventTestSupport.FakeChatHistory;
import com.dylansbogar.griddybot.advent.AdventTestSupport.InMemoryAdventMemory;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.dylansbogar.griddybot.advent.AdventTestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests the Advent Calendar algorithm end to end with a fake chat and a mocked AI, so nothing touches Discord or an
 * AI provider. Chat windows are 100 messages ("line 1" .. "line 100") and the mocked AI decides what to quote.
 */
class AdventEngineTest {

    private static final List<String> ONE_CHANNEL = List.of("c1");
    private static final List<String> TWO_CHANNELS = List.of("c1", "c2");

    private final InMemoryAdventMemory memory = new InMemoryAdventMemory();
    private final AdventEvaluator ai = mock(AdventEvaluator.class);

    private AdventEngine engine(FakeChatHistory chat, AdventEngine.Settings settings) {
        return new AdventEngine(chat, ai, memory, settings, line -> { });
    }

    // ---- the day-to-year mapping --------------------------------------------------------------------------------

    @Test
    void eachDecemberDayDrawsFromTheAgreedYear() {
        assertThat(AdventEngine.yearForDay(1)).isEqualTo(2020);
        assertThat(AdventEngine.yearForDay(2)).isEqualTo(2021);
        assertThat(AdventEngine.yearForDay(5)).isEqualTo(2021);
        assertThat(AdventEngine.yearForDay(6)).isEqualTo(2022);
        assertThat(AdventEngine.yearForDay(9)).isEqualTo(2022);
        assertThat(AdventEngine.yearForDay(10)).isEqualTo(2023);
        assertThat(AdventEngine.yearForDay(13)).isEqualTo(2023);
        assertThat(AdventEngine.yearForDay(14)).isEqualTo(2024);
        assertThat(AdventEngine.yearForDay(17)).isEqualTo(2024);
        assertThat(AdventEngine.yearForDay(18)).isEqualTo(2025);
        assertThat(AdventEngine.yearForDay(21)).isEqualTo(2025);
        assertThat(AdventEngine.yearForDay(22)).isEqualTo(2026);
        assertThat(AdventEngine.yearForDay(25)).isEqualTo(2026);
        assertThat(AdventEngine.yearForDay(24)).isEqualTo(2026);
        assertThat(AdventEngine.yearForDay(31)).isEqualTo(2026);
    }

    @Test
    void theSeventeenthsMiddayPostStartsTheLatestYears() {
        // Days 1-17 ran one post a day; from the 17th's 12pm post the calendar moves on to 2025 and 2026.
        assertThat(AdventEngine.yearFor(17, 1)).isEqualTo(2024);
        assertThat(AdventEngine.yearFor(17, 2)).isEqualTo(2025);
        assertThat(AdventEngine.yearFor(21, 2)).isEqualTo(2025);
        assertThat(AdventEngine.yearFor(22, 1)).isEqualTo(2026);
        assertThat(AdventEngine.yearFor(25, 2)).isEqualTo(2026);
        assertThat(AdventEngine.Settings.daily(List.of("c"), 17, 2).year()).isEqualTo(2025);
    }

    // ---- picking a winner ---------------------------------------------------------------------------------------

    @Test
    void aWindowThatMeetsTheBarIsPosted() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(call(5, 10, 11), call(8, 20, 21), call(6, 30, 31));

        AdventEngine.Outcome outcome = engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 3, 3, 1)).run();

        assertThat(outcome).isNotNull();
        assertThat(outcome.belowThreshold()).isFalse();
        assertThat(outcome.score()).isEqualTo(8.0);
        assertThat(outcome.text()).contains("line 20").contains("line 21").doesNotContain("line 10");
        verify(ai, times(3)).evaluate(anyString());
        verify(ai, never()).rank(anyString(), anyInt());
    }

    @Test
    void whenSeveralWindowsPassTheRankingCallChoosesTheBest() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(call(8, 10, 11), call(8, 20, 21), call(3, 30, 31));
        // The candidates are shuffled, so find the one containing "line 20" and rank it first.
        when(ai.rank(anyString(), anyInt())).thenAnswer(inv -> {
            String prompt = inv.getArgument(0);
            int twentyIsCandidate = prompt.indexOf("line 20") < prompt.indexOf("line 10") ? 1 : 2;
            return new Ranking(List.of(twentyIsCandidate, 3 - twentyIsCandidate), "funnier", "{}", 50, 10, 5);
        });

        AdventEngine.Outcome outcome = engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 3, 3, 1)).run();

        verify(ai, times(1)).rank(anyString(), anyInt());
        assertThat(outcome.text()).contains("line 20").doesNotContain("line 10");
    }

    @Test
    void ifTheRankingCallFailsTheHighestScoreWins() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(call(7, 10, 11), call(9, 20, 21), call(3, 30, 31));
        when(ai.rank(anyString(), anyInt())).thenThrow(new RuntimeException("ai down"));

        AdventEngine.Outcome outcome = engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 3, 3, 1)).run();

        assertThat(outcome.score()).isEqualTo(9.0);
        assertThat(outcome.text()).contains("line 20");
    }

    @Test
    void threeDifferentPeopleInAMomentAddABonusThatCanLiftItOverTheBar() throws Exception {
        // Messages 1, 2, 3 are Alice, Bob and Cara. A 6 plus the +1 bonus meets the 7 bar.
        when(ai.evaluate(anyString())).thenReturn(call(6, 1, 2, 3));

        AdventEngine.Outcome outcome = engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 1, 1, 1)).run();

        assertThat(outcome.belowThreshold()).isFalse();
        assertThat(outcome.score()).isEqualTo(7.0);
    }

    @Test
    void twoPeopleGetNoBonus() throws Exception {
        // Messages 1 and 2 are Alice and Bob, so a 6 stays a 6 and does not pass.
        when(ai.evaluate(anyString())).thenReturn(call(6, 1, 2));

        AdventEngine.Outcome outcome = engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 1, 1, 1)).run();

        assertThat(outcome.belowThreshold()).isTrue();
        assertThat(outcome.score()).isEqualTo(6.0);
    }

    // ---- nothing passes: a random pick from the top three -------------------------------------------------------

    @Test
    void ifNothingMeetsTheBarItPicksFromTheThreeHighestRatedAndNeverTheRest() throws Exception {
        Set<Double> picked = new HashSet<>();
        for (long seed = 1; seed <= 30; seed++) {
            AdventEvaluator seededAi = mock(AdventEvaluator.class);
            // Five windows, all below the bar of 7. Only 6, 5 and 4 are in the top three. (Messages 1 and 2 are
            // two people, so there is no bonus.)
            when(seededAi.evaluate(anyString())).thenReturn(call(2, 1, 2), call(4, 1, 2), call(5, 1, 2),
                    call(6, 1, 2), call(3, 1, 2));

            AdventEngine.Outcome outcome = new AdventEngine(FakeChatHistory.withChannels("c1"), seededAi,
                    new InMemoryAdventMemory(), settings(ONE_CHANNEL, 1, 5, seed), line -> { }).run();

            assertThat(outcome).isNotNull();
            assertThat(outcome.belowThreshold()).isTrue();
            picked.add(outcome.score());
        }
        assertThat(picked).isSubsetOf(4.0, 5.0, 6.0); // never the 3 or the 2
        assertThat(picked).hasSizeGreaterThan(1);     // and it really is random across the three
    }

    @Test
    void theBelowTheBarPickComesAfterEveryAttemptHasBeenUsed() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(call(5, 1, 2));

        AdventEngine.Outcome outcome = engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 3, 3, 1)).run();

        assertThat(outcome.belowThreshold()).isTrue();
        verify(ai, times(9)).evaluate(anyString()); // 3 attempts x 3 windows, then the pick
    }

    @Test
    void aQuoteTheModelMadeUpIsNeverPostedEvenWithAHighScore() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(inventedQuote(10));

        AdventEngine.Outcome outcome = engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 2, 2, 1)).run();

        assertThat(outcome).isNull(); // not a pass, and not eligible for the below-the-bar pick either
    }

    @Test
    void ifTheAiFailsEveryTimeNothingIsPosted() throws Exception {
        when(ai.evaluate(anyString())).thenThrow(new RuntimeException("ai down"));

        AdventEngine.Outcome outcome = engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 2, 2, 1)).run();

        assertThat(outcome).isNull();
    }

    // ---- the windows themselves ---------------------------------------------------------------------------------

    @Test
    void threeWindowsPerAttemptWithOneChannelAndFourWithTwo() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(call(3, 1, 2));

        engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 1, null, 1)).run();
        verify(ai, times(3)).evaluate(anyString());

        AdventEvaluator ai2 = mock(AdventEvaluator.class);
        when(ai2.evaluate(anyString())).thenReturn(call(3, 1, 2));
        new AdventEngine(FakeChatHistory.withChannels("c1", "c2"), ai2, new InMemoryAdventMemory(),
                settings(TWO_CHANNELS, 1, null, 1), line -> { }).run();
        verify(ai2, times(4)).evaluate(anyString());
    }

    @Test
    void bothChannelsAreUsedAndAChannelThatIsNotThereIsSkipped() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(call(3, 1, 2));
        FakeChatHistory chat = FakeChatHistory.withChannels("c1", "c2");

        new AdventEngine(chat, ai, memory, settings(List.of("c1", "c2", "missing"), 3, 4, 1), line -> { }).run();

        assertThat(new HashSet<>(chat.fetchedChannelIds())).containsExactlyInAnyOrder("c1", "c2");
    }

    @Test
    void aChannelThatDidNotExistYetInTheChosenYearIsNotUsed() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(call(3, 1, 2));
        FakeChatHistory chat = FakeChatHistory.withChannels("c1");

        // The fake channels were created in 2020, so a 2019 range is empty and there is nothing to scan.
        AdventEngine.Settings in2019 = new AdventEngine.Settings(ONE_CHANNEL, 2019, null, 1, 3, 7.0, 1.0, false,
                false, 1L);
        AdventEngine.Outcome outcome = new AdventEngine(chat, ai, memory, in2019, line -> { }).run();

        assertThat(outcome).isNull();
        verify(ai, never()).evaluate(anyString());
    }

    @Test
    void aWindowWithTooFewMessagesIsSkippedWithoutAnAiCall() throws Exception {
        engine(FakeChatHistory.withChannels("c1").messagesPerWindow(5), settings(ONE_CHANNEL, 1, 3, 1)).run();

        verify(ai, never()).evaluate(anyString());
    }

    @Test
    void botMessagesDoNotCountTowardsAWindow() throws Exception {
        // 90 of the 100 messages are from a bot, leaving 10, below the 15 needed.
        engine(FakeChatHistory.withChannels("c1").firstMessagesAreBots(90), settings(ONE_CHANNEL, 1, 3, 1)).run();

        verify(ai, never()).evaluate(anyString());
    }

    // ---- memory: never the same chat or moment twice ------------------------------------------------------------

    @Test
    void everyWindowCheckedIsRecordedSoLaterDaysDoNotCheckItAgain() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(call(3, 1, 2));

        engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 1, 3, 1)).run();

        assertThat(memory.recordedChecked).hasSize(3);
        assertThat(memory.recordedChecked).allSatisfy(span -> {
            assertThat(span.channelId()).isEqualTo("c1");
            assertThat(span.end()).isGreaterThan(span.start()); // a real span of 99 minutes
        });
    }

    @Test
    void windowsOverlappingChatAlreadyCheckedOnAnEarlierDayAreNotEvaluated() throws Exception {
        memory.checked.add(new CheckedSpan("c1", START_OF_2024, END_OF_2024)); // all of 2024 already checked
        when(ai.evaluate(anyString())).thenReturn(call(9, 1, 2));
        FakeChatHistory chat = FakeChatHistory.withChannels("c1");

        AdventEngine.Outcome outcome = engine(chat, settings(ONE_CHANNEL, 2, 3, 1)).run();

        assertThat(outcome).isNull();
        verify(ai, never()).evaluate(anyString()); // skipped before any AI call, so no cost
        assertThat(chat.fetchedChannelIds()).isEmpty(); // and without even fetching the chat from Discord
    }

    @Test
    void aWindowWhoseAiCallFailedIsNotRememberedAsCheckedSoALaterRunCanTryItAgain() throws Exception {
        when(ai.evaluate(anyString())).thenThrow(new RuntimeException("Provider returned error"));

        engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 1, 3, 1)).run();

        assertThat(memory.recordedChecked).isEmpty();
    }

    @Test
    void aWindowThatWasEvaluatedIsRememberedEvenIfItDidNotMakeTheBar() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(call(3, 1, 2));

        engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 1, 3, 1)).run();

        assertThat(memory.recordedChecked).hasSize(3);
    }

    @Test
    void aWindowTooThinToBeWorthAnAiCallIsRememberedSoItIsNeverFetchedAgain() throws Exception {
        engine(FakeChatHistory.withChannels("c1").messagesPerWindow(5), settings(ONE_CHANNEL, 1, 2, 1)).run();

        assertThat(memory.recordedChecked).isNotEmpty();
    }

    @Test
    void aModelThatNumberedItsQuotesWrongButQuotedRealWordsStillGetsPosted() throws Exception {
        // The failure seen on 1 December: right words, but the # numbers swapped. Lines 11 and 12 say "line 11" and
        // "line 12" (Cara and Dan).
        when(ai.evaluate(anyString())).thenReturn(new AdventEvaluator.Call(new AdventEvaluator.Result(8, "funny",
                "exchange", List.of(new AdventEvaluator.Quote(11, "line 12"), new AdventEvaluator.Quote(12, "line 11")),
                12, "because", "none", false, ""), "{}", 1, 1, 1));

        AdventEngine.Outcome outcome = engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 1, 1, 1)).run();

        assertThat(outcome).isNotNull();
        assertThat(outcome.belowThreshold()).isFalse();
        assertThat(outcome.text()).contains("> Cara: line 11\n> Dan: line 12\n"); // back in chat order
    }

    @Test
    void windowsAroundAMomentThatWasAlreadyPostedAreNotEvaluatedEither() throws Exception {
        memory.posted.add(new PostedMoment("c1", START_OF_2024, END_OF_2024, "https://discord.com/old"));
        when(ai.evaluate(anyString())).thenReturn(call(9, 1, 2));

        AdventEngine.Outcome outcome = engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 2, 3, 1)).run();

        assertThat(outcome).isNull();
        verify(ai, never()).evaluate(anyString());
    }

    @Test
    void aWindowThatOverlapsOneAlreadyFetchedInTheSameRunIsReRolledNotRepeated() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(call(3, 1, 2));
        InMemoryAdventMemory mem = new InMemoryAdventMemory();

        new AdventEngine(FakeChatHistory.withChannels("c1"), ai, mem, settings(ONE_CHANNEL, 1, 6, 7), line -> { }).run();

        // No two recorded windows overlap.
        List<CheckedSpan> spans = new ArrayList<>(mem.recordedChecked);
        for (int i = 0; i < spans.size(); i++) {
            for (int j = i + 1; j < spans.size(); j++) {
                boolean overlap = spans.get(i).start() <= spans.get(j).end() && spans.get(i).end() >= spans.get(j).start();
                assertThat(overlap).as("windows %d and %d", i, j).isFalse();
            }
        }
    }

    // ---- the post itself ----------------------------------------------------------------------------------------

    @Test
    void aSingleSpeakerIsQuotedOnceAndCreditedWithTheDate() throws Exception {
        // Messages 1 and 5 are both Alice.
        when(ai.evaluate(anyString())).thenReturn(call(8, 1, 5));

        String text = engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 1, 1, 1)).run().text();

        assertThat(text).startsWith("The GTNH Advent Calendar ").contains("Message of the Day:");
        assertThat(text).contains("> line 1\n> line 5\n");
        assertThat(text).contains("[Link](https://discord.com/channels/1/c1/c1-");
        assertThat(text).containsPattern("- Alice \\(\\d{4}-\\d{2}-\\d{2}\\)");
    }

    @Test
    void severalSpeakersAreEachNamedOnTheirOwnLine() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(call(8, 1, 2));

        String text = engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 1, 1, 1)).run().text();

        assertThat(text).contains("> Alice: line 1\n> Bob: line 2\n");
        assertThat(text).doesNotContain("- Alice (");
    }

    @Test
    void aMultiLineMessageStaysAQuoteOnEveryLine() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(new AdventEvaluator.Call(new AdventEvaluator.Result(8, "funny",
                "single_quote", List.of(new AdventEvaluator.Quote(5, "first ⏎ second")), 5, "because", "none", false, ""),
                "{}", 1, 1, 1));

        String text = engine(FakeChatHistory.withChannels("c1").text(5, "first\nsecond"),
                settings(ONE_CHANNEL, 1, 1, 1)).run().text();

        assertThat(text).contains("> first\n> second\n");
    }

    @Test
    void aVeryLongQuoteIsTrimmedSoThePostFitsInOneDiscordMessage() throws Exception {
        String huge = "x".repeat(3000);
        when(ai.evaluate(anyString())).thenReturn(new AdventEvaluator.Call(new AdventEvaluator.Result(8, "funny",
                "single_quote", List.of(new AdventEvaluator.Quote(5, huge)), 5, "because", "none", false, ""),
                "{}", 1, 1, 1));

        String text = engine(FakeChatHistory.withChannels("c1").text(5, huge), settings(ONE_CHANNEL, 1, 1, 1)).run().text();

        assertThat(text.length()).isLessThan(2000);
        assertThat(text).contains("…");
    }

    @Test
    void theOutcomeRemembersWhereTheMomentCameFromSoItCanNeverBePostedAgain() throws Exception {
        when(ai.evaluate(anyString())).thenReturn(call(8, 10, 11, 12));

        AdventEngine.Outcome outcome = engine(FakeChatHistory.withChannels("c1"), settings(ONE_CHANNEL, 1, 1, 1)).run();

        PostedMoment moment = outcome.toPostedMoment();
        assertThat(moment.channelId()).isEqualTo("c1");
        assertThat(moment.end() - moment.start()).isEqualTo(2 * 60_000L); // messages 10 to 12 are two minutes apart
        assertThat(moment.link()).startsWith("https://discord.com/channels/1/c1/");
    }
}
