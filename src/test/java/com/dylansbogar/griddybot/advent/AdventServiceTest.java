package com.dylansbogar.griddybot.advent;

import com.dylansbogar.griddybot.entities.AdventPost;
import com.dylansbogar.griddybot.repositories.AdventCheckedWindowRepository;
import com.dylansbogar.griddybot.repositories.AdventPostRepository;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests when the Advent Calendar posts, and that it can never post twice. Discord, the database repositories and the
 * algorithm are all mocked, so these only exercise the service's own rules.
 */
class AdventServiceTest {

    /** 09:00 on 1 December in Melbourne. Melbourne is on daylight saving (UTC+11) in December. */
    private static final Instant DEC_1_9AM_MELBOURNE = Instant.parse("2026-11-30T22:00:00Z");
    private static final LocalDate DEC_1 = LocalDate.of(2026, 12, 1);

    private final AdventPostRepository postRepo = mock(AdventPostRepository.class);
    private final AdventCheckedWindowRepository checkedRepo = mock(AdventCheckedWindowRepository.class);
    private final JDA jda = mock(JDA.class);
    private final TextChannel channel = mock(TextChannel.class);
    private final MessageCreateAction sendAction = mock(MessageCreateAction.class, RETURNS_SELF);
    private final AtomicInteger engineRuns = new AtomicInteger();

    private final AdventEngine.Outcome outcome = new AdventEngine.Outcome(
            "The GTNH Advent Calendar 2026\n\nMessage of the Day:\n> a joke\n", "https://discord.com/channels/1/2/3",
            "791510841446236181", 1_000L, 2_000L, 8.0, false);

    @BeforeEach
    void discordAcceptsMessages() {
        when(jda.getTextChannelById(AdventService.POST_CHANNEL_ID)).thenReturn(channel);
        when(channel.sendMessage(any(CharSequence.class))).thenReturn(sendAction);
        when(channel.canTalk()).thenReturn(true);
        when(channel.getName()).thenReturn("actually-gtnh");
        doReturn(mock(Message.class)).when(sendAction).complete();
    }

    private AdventService serviceAt(Instant now) {
        return serviceAt(now, (j, day, memory) -> {
            engineRuns.incrementAndGet();
            return outcome;
        });
    }

    private AdventService serviceAt(Instant now, AdventService.EngineRunner runner) {
        return new AdventService(postRepo, checkedRepo, Clock.fixed(now, AdventEngine.MELBOURNE), runner);
    }

    // ---- when it posts ------------------------------------------------------------------------------------------

    @Test
    void itPostsAtNineAmMelbourneTimeDuringDaylightSaving() {
        serviceAt(DEC_1_9AM_MELBOURNE).postToday(jda);

        verify(channel).sendMessage(outcome.text());
        assertThat(engineRuns).hasValue(1);
    }

    @Test
    void itDoesNotPostOneSecondBeforeNineAmMelbourneTime() {
        serviceAt(DEC_1_9AM_MELBOURNE.minusSeconds(1)).postToday(jda);

        verify(channel, never()).sendMessage(any(CharSequence.class));
        assertThat(engineRuns).hasValue(0);
    }

    @Test
    void itDoesNothingOutsideDecember() {
        serviceAt(Instant.parse("2026-11-29T22:00:00Z")).postToday(jda); // 9am on 30 November

        verify(channel, never()).sendMessage(any(CharSequence.class));
        assertThat(engineRuns).hasValue(0);
    }

    @Test
    void itStillPostsLaterInTheDayIfTheEarlierAttemptsFailed() {
        serviceAt(DEC_1_9AM_MELBOURNE.plusSeconds(5 * 3600)).postToday(jda); // 2pm

        verify(channel).sendMessage(outcome.text());
    }

    @Test
    void itUsesTheDayOfTheMonthForTheRun() {
        AtomicInteger dayUsed = new AtomicInteger();
        serviceAt(Instant.parse("2026-12-24T22:00:00Z"), (j, day, memory) -> { // 9am on 25 December
            dayUsed.set(day);
            return outcome;
        }).postToday(jda);

        assertThat(dayUsed).hasValue(25);
    }

    // ---- posting at most once a day -----------------------------------------------------------------------------

    @Test
    void ifTodayWasAlreadyPostedARestartDoesNotPostAgain() {
        when(postRepo.existsByPostDate(DEC_1)).thenReturn(true);

        serviceAt(DEC_1_9AM_MELBOURNE.plusSeconds(3600)).postToday(jda); // the bot restarts at 10am

        verify(channel, never()).sendMessage(any(CharSequence.class));
        assertThat(engineRuns).hasValue(0); // and it doesn't even spend AI calls looking for a quote
    }

    @Test
    void callingItRepeatedlyThroughTheDayPostsExactlyOnce() {
        // A small stateful stand-in for the database: once a post is saved, the day counts as posted.
        AtomicBoolean saved = new AtomicBoolean(false);
        when(postRepo.existsByPostDate(any())).thenAnswer(inv -> saved.get());
        when(postRepo.save(any(AdventPost.class))).thenAnswer(inv -> {
            saved.set(true);
            return inv.getArgument(0);
        });
        AdventService service = serviceAt(DEC_1_9AM_MELBOURNE);

        service.postToday(jda); // 9am
        service.postToday(jda); // the hourly retry at 10am
        service.postToday(jda); // a restart at 11am

        verify(channel, times(1)).sendMessage(any(CharSequence.class));
        assertThat(engineRuns).hasValue(1);
    }

    @Test
    void theDayIsReservedInTheDatabaseBeforeTheMessageIsSent() {
        serviceAt(DEC_1_9AM_MELBOURNE).postToday(jda);

        InOrder order = inOrder(postRepo, channel);
        order.verify(postRepo).save(any(AdventPost.class));
        order.verify(channel).sendMessage(any(CharSequence.class));
    }

    @Test
    void theReservationRecordsTodaysDateAndWhereTheMomentCameFrom() {
        serviceAt(DEC_1_9AM_MELBOURNE).postToday(jda);

        org.mockito.ArgumentCaptor<AdventPost> saved = org.mockito.ArgumentCaptor.forClass(AdventPost.class);
        verify(postRepo).save(saved.capture());
        assertThat(saved.getValue().getPostDate()).isEqualTo(DEC_1);
        assertThat(saved.getValue().getChannelId()).isEqualTo("791510841446236181");
        assertThat(saved.getValue().getSpanStart()).isEqualTo(1_000L);
        assertThat(saved.getValue().getSpanEnd()).isEqualTo(2_000L);
        assertThat(saved.getValue().getLink()).isEqualTo("https://discord.com/channels/1/2/3");
    }

    @Test
    void ifAnotherRunAlreadyReservedTodayThisOneDoesNotSend() {
        // E.g. a second bot instance got there first: the unique post date rejects ours.
        doThrow(new DataIntegrityViolationException("duplicate post date")).when(postRepo).save(any(AdventPost.class));

        serviceAt(DEC_1_9AM_MELBOURNE).postToday(jda);

        verify(channel, never()).sendMessage(any(CharSequence.class));
        verify(postRepo, never()).deleteByPostDate(any()); // it must not release the other run's reservation
    }

    @Test
    void ifSendingFailsTheDayIsReleasedSoTheRetryCanPostIt() {
        doThrow(new RuntimeException("discord is down")).when(sendAction).complete();

        serviceAt(DEC_1_9AM_MELBOURNE).postToday(jda);

        verify(postRepo).deleteByPostDate(DEC_1);
    }

    // ---- when there is nothing to post --------------------------------------------------------------------------

    @Test
    void ifNothingCouldBeEvaluatedNothingIsPostedOrReserved() {
        serviceAt(DEC_1_9AM_MELBOURNE, (j, day, memory) -> null).postToday(jda);

        verify(channel, never()).sendMessage(any(CharSequence.class));
        verify(postRepo, never()).save(any(AdventPost.class));
    }

    @Test
    void ifThePostChannelIsMissingNothingIsPickedOrReserved() {
        when(jda.getTextChannelById(AdventService.POST_CHANNEL_ID)).thenReturn(null);

        serviceAt(DEC_1_9AM_MELBOURNE).postToday(jda);

        verify(postRepo, never()).save(any(AdventPost.class));
        assertThat(engineRuns).hasValue(0); // and no AI calls were spent on picking a quote
    }

    @Test
    void ifGriddyCannotSendMessagesThereNoAiCallsAreSpentPickingAQuote() {
        // The check happens first, so a missing Send Messages permission is reported straight away instead of after
        // all the work of picking a quote.
        when(channel.canTalk()).thenReturn(false);

        serviceAt(DEC_1_9AM_MELBOURNE).postToday(jda);

        assertThat(engineRuns).hasValue(0);
        verify(postRepo, never()).save(any(AdventPost.class));
        verify(channel, never()).sendMessage(any(CharSequence.class));
    }

    @Test
    void anErrorInTheAlgorithmIsContainedAndNothingIsPosted() {
        serviceAt(DEC_1_9AM_MELBOURNE, (j, day, memory) -> {
            throw new IllegalStateException("boom");
        }).postToday(jda);

        verify(channel, never()).sendMessage(any(CharSequence.class));
        verify(postRepo, never()).save(any(AdventPost.class));
    }

    // ---- what the post looks like to Discord --------------------------------------------------------------------

    @Test
    void thePostNeverPingsAnyoneAndHasNoLinkPreviews() {
        serviceAt(DEC_1_9AM_MELBOURNE).postToday(jda);

        verify(sendAction).setSuppressEmbeds(true);
        verify(sendAction).setAllowedMentions(List.of());
    }

    // ---- not retrying forever -----------------------------------------------------------------------------------

    @Test
    void itStopsRetryingForTheDayAfterFourFailedRuns() {
        AdventService service = serviceAt(DEC_1_9AM_MELBOURNE, (j, day, memory) -> {
            engineRuns.incrementAndGet();
            return null; // nothing could be evaluated, e.g. the AI is down
        });

        for (int hour = 0; hour < 12; hour++) service.postToday(jda); // the hourly job from 9am to 8pm

        assertThat(engineRuns).hasValue(AdventService.MAX_FAILED_RUNS_PER_DAY);
        verify(channel, never()).sendMessage(any(CharSequence.class));
    }

    @Test
    void aRunThatErrorsCountsAsFailedToo() {
        AdventService service = serviceAt(DEC_1_9AM_MELBOURNE, (j, day, memory) -> {
            engineRuns.incrementAndGet();
            throw new IllegalStateException("boom");
        });

        for (int i = 0; i < 10; i++) service.postToday(jda);

        assertThat(engineRuns).hasValue(AdventService.MAX_FAILED_RUNS_PER_DAY);
    }

    @Test
    void aFailedRunDoesNotStopALaterRunFromPostingBeforeTheLimit() {
        AtomicInteger runs = new AtomicInteger();
        AdventService service = serviceAt(DEC_1_9AM_MELBOURNE, (j, day, memory) -> {
            runs.incrementAndGet();
            return runs.get() < 3 ? null : outcome; // fails twice, then works
        });

        service.postToday(jda);
        service.postToday(jda);
        service.postToday(jda);

        verify(channel, times(1)).sendMessage(outcome.text());
    }

    @Test
    void permissionProblemsDoNotUseUpTheRetriesBecauseNoAiCallsWereSpent() {
        when(channel.canTalk()).thenReturn(false);
        AdventService service = serviceAt(DEC_1_9AM_MELBOURNE);
        for (int i = 0; i < 8; i++) service.postToday(jda);
        assertThat(engineRuns).hasValue(0);

        when(channel.canTalk()).thenReturn(true); // the permission is fixed
        service.postToday(jda);

        verify(channel).sendMessage(outcome.text()); // and it still gets its full set of tries
    }

    @Test
    void aNewDayStartsWithAFreshSetOfTries() {
        java.util.concurrent.atomic.AtomicReference<Instant> now = new java.util.concurrent.atomic.AtomicReference<>(DEC_1_9AM_MELBOURNE);
        Clock movingClock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return AdventEngine.MELBOURNE;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        AtomicBoolean aiWorks = new AtomicBoolean(false);
        AdventService service = new AdventService(postRepo, checkedRepo, movingClock, (j, day, memory) -> {
            engineRuns.incrementAndGet();
            return aiWorks.get() ? outcome : null;
        });

        for (int i = 0; i < 6; i++) service.postToday(jda); // day 1 gives up after its tries
        assertThat(engineRuns).hasValue(AdventService.MAX_FAILED_RUNS_PER_DAY);

        now.set(DEC_1_9AM_MELBOURNE.plusSeconds(24 * 3600)); // 9am on 2 December
        aiWorks.set(true);
        service.postToday(jda);

        verify(channel).sendMessage(outcome.text());
    }

    // ---- the log -----------------------------------------------------------------------------------------------

    @Test
    void theStartupLogLineNeverFailsEvenBeforeDecemberAndNeverNeedsTheNetwork() {
        serviceAt(Instant.parse("2026-11-29T22:00:00Z")).logStartup(); // would throw if it touched Discord or the AI
        verify(postRepo).existsByPostDate(LocalDate.of(2026, 11, 30));
    }

    @Test
    void theAlgorithmsTraceLinesGoToTheLogWithoutTheirLeadingBlankLines() {
        java.util.List<String> logged = new java.util.ArrayList<>();
        org.slf4j.Logger log = mock(org.slf4j.Logger.class);
        doAnswer(inv -> logged.add(inv.getArgument(0))).when(log).info(anyString());

        AdventService.traceTo(log).accept("\n==================== ATTEMPT 1 / 3 ====================");
        AdventService.traceTo(log).accept("\n\n[window 1] #gtnh, pivot 2020-12-25 03:10 UTC");
        AdventService.traceTo(log).accept("  fetched 100 in 500ms");

        assertThat(logged).containsExactly("==================== ATTEMPT 1 / 3 ====================",
                "[window 1] #gtnh, pivot 2020-12-25 03:10 UTC", "  fetched 100 in 500ms");
    }
}
