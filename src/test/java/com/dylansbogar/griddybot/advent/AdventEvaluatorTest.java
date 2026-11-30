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
