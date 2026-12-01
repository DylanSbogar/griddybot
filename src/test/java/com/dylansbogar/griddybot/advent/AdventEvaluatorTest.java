package com.dylansbogar.griddybot.advent;

import com.dylansbogar.griddybot.advent.AdventEvaluator.Quote;
import com.dylansbogar.griddybot.advent.AdventEvaluator.Result;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Tests the parts of the evaluator that need no AI: quote verification and building the prompt. */
class AdventEvaluatorTest {

    private static Result quoting(int linkIdx, Quote... quotes) {
        return new Result(8, "funny", "exchange", List.of(quotes), linkIdx, "because", "none", false, "");
    }

    // ---- quote verification: the model must not invent or reword anything ---------------------------------------

    @Test
    void aQuoteThatIsExactlyWhatWasSaidVerifies() {
        List<String> chat = List.of("hello world", "second message");

        assertThat(AdventEvaluator.verify(quoting(1, new Quote(1, "hello world")), chat)).isEmpty();
    }

    @Test
    void aTrimmedPartOfAMessageStillVerifies() {
        List<String> chat = List.of("hello world", "second message");

        assertThat(AdventEvaluator.verify(quoting(1, new Quote(1, "hello")), chat)).isEmpty();
    }

    @Test
    void newlinesAndExtraSpacesDoNotCountAsDifferences() {
        List<String> chat = List.of("first ⏎ second   third");

        assertThat(AdventEvaluator.verify(quoting(1, new Quote(1, "first second third")), chat)).isEmpty();
    }

    @Test
    void aRewordedQuoteFails() {
        List<String> chat = List.of("hello world");

        List<String> problems = AdventEvaluator.verify(quoting(1, new Quote(1, "hello there")), chat);

        assertThat(problems).hasSize(1);
        assertThat(problems.get(0)).contains("NOT verbatim");
    }

    @Test
    void aQuoteWithDifferentCapitalisationFails() {
        // Fixing the case would be changing what someone said, so it must not verify.
        assertThat(AdventEvaluator.verify(quoting(1, new Quote(1, "HELLO world")), List.of("hello world"))).isNotEmpty();
    }

    @Test
    void aQuoteWithAMistakeKeptIntactVerifies() {
        // Typos are part of the joke ("earfquake"), so a verbatim quote must keep them.
        assertThat(AdventEvaluator.verify(quoting(1, new Quote(1, "Earfquake")), List.of("Earfquake"))).isEmpty();
    }

    @Test
    void aQuotePointingAtAMessageThatDoesNotExistFails() {
        List<String> problems = AdventEvaluator.verify(quoting(1, new Quote(5, "hello")), List.of("hello"));

        assertThat(problems).anyMatch(p -> p.contains("doesn't exist"));
    }

    @Test
    void anEmptyQuoteFails() {
        assertThat(AdventEvaluator.verify(quoting(1, new Quote(1, "  ")), List.of("hello"))).isNotEmpty();
    }

    @Test
    void noQuotesAtAllFails() {
        assertThat(AdventEvaluator.verify(quoting(1), List.of("hello"))).contains("no quotes returned");
    }

    @Test
    void aLinkToAMessageThatDoesNotExistFails() {
        List<String> problems = AdventEvaluator.verify(quoting(9, new Quote(1, "hello")), List.of("hello"));

        assertThat(problems).anyMatch(p -> p.contains("link_idx"));
    }

    // ---- repairing mis-numbered quotes --------------------------------------------------------------------------

    @Test
    void quotesAlreadyNumberedRightAreLeftAlone() {
        List<String> chat = List.of("one", "two", "three");
        Result r = quoting(2, new Quote(1, "one"), new Quote(2, "two"));

        assertThat(AdventEvaluator.repair(r, chat).quotes()).containsExactly(new Quote(1, "one"), new Quote(2, "two"));
    }

    @Test
    void swappedNumbersAreFixedAndPutBackInChatOrder() {
        // The first real failure on 1 December: the model quoted real words but swapped #32 and #33.
        List<String> chat = List.of("you wnated them to die", "u framed me");
        Result r = quoting(2, new Quote(1, "u framed me"), new Quote(2, "you wnated them to die"));

        Result fixed = AdventEvaluator.repair(r, chat);

        assertThat(fixed.quotes()).containsExactly(new Quote(1, "you wnated them to die"), new Quote(2, "u framed me"));
        assertThat(AdventEvaluator.verify(fixed, chat)).isEmpty();
    }

    @Test
    void whenTheSameWordsAppearTwiceTheNearestMessageToTheGivenNumberIsUsed() {
        List<String> chat = List.of("lol", "something", "something else", "lol", "end");

        Result fixed = AdventEvaluator.repair(quoting(5, new Quote(5, "lol")), chat);

        assertThat(fixed.quotes()).containsExactly(new Quote(4, "lol")); // #4 is nearer to #5 than #1
    }

    @Test
    void madeUpTextIsNeverRepairedSoItStillFailsVerification() {
        List<String> chat = List.of("one", "two");
        Result fixed = AdventEvaluator.repair(quoting(1, new Quote(1, "something never said")), chat);

        assertThat(fixed.quotes()).containsExactly(new Quote(1, "something never said"));
        assertThat(AdventEvaluator.verify(fixed, chat)).isNotEmpty();
    }

    @Test
    void repairingNeverChangesWhatWasQuoted() {
        List<String> chat = List.of("alpha", "beta");
        Result fixed = AdventEvaluator.repair(quoting(1, new Quote(2, "alpha"), new Quote(1, "beta")), chat);

        assertThat(fixed.quotes()).extracting(Quote::text).containsExactlyInAnyOrder("alpha", "beta");
    }

    @Test
    void aQuoteListedTwiceIsKeptOnce() {
        List<String> chat = List.of("one", "two");

        Result fixed = AdventEvaluator.repair(quoting(1, new Quote(1, "one"), new Quote(2, "one")), chat);

        assertThat(fixed.quotes()).containsExactly(new Quote(1, "one"));
    }

    // ---- AI calls: retries and error detail ---------------------------------------------------------------------

    private static final String GOOD_JSON = "{\"score\": 8, \"category\": \"funny\", \"format\": \"exchange\", "
            + "\"quotes\": [{\"idx\": 1, \"text\": \"a\"}], \"link_idx\": 1, \"reason\": \"r\", \"cut_off\": \"none\", "
            + "\"safety\": {\"flag\": false, \"note\": \"\"}}";

    /** An evaluator whose network call is scripted: it fails `failures` times, then answers. Records the pauses. */
    private static class ScriptedEvaluator extends AdventEvaluator {
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        final List<Long> pauses = new java.util.ArrayList<>();
        private final int failures;
        private final RuntimeException failure;

        ScriptedEvaluator(int failures, RuntimeException failure) {
            super(Backend.OPENROUTER, "key", "model", 7);
            this.failures = failures;
            this.failure = failure;
        }

        @Override
        Raw callOnce(String system, String user) throws Exception {
            if (calls.incrementAndGet() <= failures) throw failure;
            return new Raw(GOOD_JSON, 10, 5, 1);
        }

        @Override
        void pause(long millis) {
            pauses.add(millis);
        }
    }

    @Test
    void aTransientProviderErrorIsRetriedAndThenSucceeds() throws Exception {
        ScriptedEvaluator ai = new ScriptedEvaluator(2, new AdventEvaluator.RetryableAiException("Provider returned error", null));

        AdventEvaluator.Call call = ai.evaluate("chat");

        assertThat(call.result().score()).isEqualTo(8.0);
        assertThat(ai.calls).hasValue(3);
        assertThat(ai.pauses).containsExactly(2000L, 4000L); // the pause grows between tries
    }

    @Test
    void itGivesUpAfterThreeTriesAndSaysWhy() {
        ScriptedEvaluator ai = new ScriptedEvaluator(99, new AdventEvaluator.RetryableAiException("Provider returned error", null));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ai.evaluate("chat"))
                .hasMessageContaining("Provider returned error");
        assertThat(ai.calls).hasValue(3);
    }

    @Test
    void aDroppedConnectionIsRetriedToo() throws Exception {
        ScriptedEvaluator ai = new ScriptedEvaluator(0, null) {
            @Override
            Raw callOnce(String system, String user) throws java.io.IOException {
                if (calls.incrementAndGet() == 1) throw new java.io.IOException("connection reset");
                return new Raw(GOOD_JSON, 10, 5, 1);
            }
        };

        assertThat(ai.evaluate("chat").result().score()).isEqualTo(8.0);
        assertThat(ai.calls).hasValue(2);
    }

    @Test
    void aBadKeyOrNoCreditIsNotRetried() {
        ScriptedEvaluator ai = new ScriptedEvaluator(99, new RuntimeException("OpenRouter error (HTTP 401): No auth"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ai.evaluate("chat")).hasMessageContaining("401");
        assertThat(ai.calls).hasValue(1);
        assertThat(ai.pauses).isEmpty();
    }

    @Test
    void theErrorMessageIncludesTheProvidersOwnReason() {
        org.json.JSONObject err = new org.json.JSONObject("{\"message\": \"Provider returned error\", \"code\": 502, "
                + "\"metadata\": {\"provider_name\": \"Groq\", \"raw\": \"rate_limit_exceeded: tokens per minute\"}}");

        RuntimeException e = AdventEvaluator.aiError("OpenRouter", 200, err);

        assertThat(e).isInstanceOf(AdventEvaluator.RetryableAiException.class);
        assertThat(e.getMessage()).contains("Provider returned error").contains("[code 502]")
                .contains("[provider Groq]").contains("rate_limit_exceeded: tokens per minute");
    }

    @Test
    void authenticationAndCreditErrorsAreNotRetryable() {
        for (int status : new int[]{401, 402, 403}) {
            RuntimeException e = AdventEvaluator.aiError("OpenRouter", status,
                    new org.json.JSONObject("{\"message\": \"nope\"}"));
            assertThat(e).as("HTTP " + status).isNotInstanceOf(AdventEvaluator.RetryableAiException.class);
        }
    }

    // ---- the prompt ---------------------------------------------------------------------------------------------

    @Test
    void thePromptIsTheRubricWithThePassLineFilledIn() {
        AdventEvaluator evaluator = new AdventEvaluator(AdventEvaluator.Backend.OPENROUTER, "key", "model", 7);

        String prompt = evaluator.systemPrompt();

        assertThat(prompt).contains("The pass line is 7");
        assertThat(prompt).doesNotContain("{{PASS_LINE}}");
        assertThat(prompt).contains("## Input format").contains("## Output format");
    }

    @Test
    void aFractionalPassLineIsWrittenWithItsDecimal() {
        AdventEvaluator evaluator = new AdventEvaluator(AdventEvaluator.Backend.OPENROUTER, "key", "model", 7.5);

        assertThat(evaluator.systemPrompt()).contains("The pass line is 7.5");
    }

    @Test
    void theRubricHasAShortStableHashSoRunsCanBeMatchedToIt() {
        AdventEvaluator a = new AdventEvaluator(AdventEvaluator.Backend.OPENROUTER, "key", "model", 7);
        AdventEvaluator b = new AdventEvaluator(AdventEvaluator.Backend.OPENROUTER, "other", "other", 7);
        AdventEvaluator differentPassLine = new AdventEvaluator(AdventEvaluator.Backend.OPENROUTER, "key", "model", 9);

        assertThat(a.rubricHash()).hasSize(8).isEqualTo(b.rubricHash());
        assertThat(differentPassLine.rubricHash()).isNotEqualTo(a.rubricHash());
    }
}
