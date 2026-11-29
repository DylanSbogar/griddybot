package com.dylansbogar.griddybot.advent;

import com.dylansbogar.griddybot.advent.AdventEvaluator.Call;
import com.dylansbogar.griddybot.advent.AdventEvaluator.Quote;
import com.dylansbogar.griddybot.advent.AdventEvaluator.Result;
import com.dylansbogar.griddybot.advent.ChatHistory.ChatMessage;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Shared fakes for the Advent Calendar tests. Nothing here talks to Discord or an AI. */
final class AdventTestSupport {
    private AdventTestSupport() {}

    static final OffsetDateTime CHANNEL_CREATED = OffsetDateTime.of(2020, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);
    private static final String[] AUTHOR_IDS = {"u1", "u2", "u3", "u4"};
    private static final String[] AUTHOR_NAMES = {"Alice", "Bob", "Cara", "Dan"};

    /** The whole of 2024 as epoch millis, for tests that need a memory entry covering a year of chat. */
    static final long START_OF_2024 = OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli();
    static final long END_OF_2024 = OffsetDateTime.of(2025, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli();

    /**
     * In-memory chat. Every window is `count` messages one minute apart, ending around the pivot. Message k (1-based)
     * says "line k" unless overridden, and the first `botCount` messages are from a bot. Authors rotate through four
     * people, so message 1 is Alice, 2 is Bob, 3 is Cara, 4 is Dan, 5 is Alice again.
     */
    static class FakeChatHistory implements ChatHistory {
        private final Map<String, String> channels = new LinkedHashMap<>();
        private int count = 100;
        private int botCount = 0;
        private final Map<Integer, String> textOverrides = new HashMap<>();
        private final List<String> fetchedChannelIds = new ArrayList<>();

        static FakeChatHistory withChannels(String... ids) {
            FakeChatHistory history = new FakeChatHistory();
            for (String id : ids) history.channels.put(id, "chan-" + id);
            return history;
        }

        FakeChatHistory messagesPerWindow(int count) {
            this.count = count;
            return this;
        }

        FakeChatHistory firstMessagesAreBots(int botCount) {
            this.botCount = botCount;
            return this;
        }

        FakeChatHistory text(int idx, String text) {
            textOverrides.put(idx, text);
            return this;
        }

        List<String> fetchedChannelIds() {
            return fetchedChannelIds;
        }

        @Override
        public Optional<Channel> channel(String channelId) {
            return channels.containsKey(channelId)
                    ? Optional.of(new Channel(channelId, channels.get(channelId), CHANNEL_CREATED))
                    : Optional.empty();
        }

        @Override
        public List<ChatMessage> around(String channelId, long epochMillis) {
            fetchedChannelIds.add(channelId);
            long start = epochMillis - 50 * 60_000L;
            List<ChatMessage> out = new ArrayList<>();
            for (int k = 1; k <= count; k++) {
                long at = start + (k - 1) * 60_000L;
                String id = channelId + "-" + at;
                out.add(new ChatMessage(
                        id, channelId,
                        AUTHOR_IDS[(k - 1) % 4], AUTHOR_NAMES[(k - 1) % 4],
                        k <= botCount, false,
                        textOverrides.getOrDefault(k, "line " + k),
                        List.of(),
                        OffsetDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneOffset.UTC),
                        null,
                        "https://discord.com/channels/1/" + channelId + "/" + id));
            }
            return out;
        }
    }

    /** An AI verdict that quotes the given messages (each quote is "line k", matching the fake chat). */
    static Call call(double score, int... idxs) {
        List<Quote> quotes = new ArrayList<>();
        for (int idx : idxs) quotes.add(new Quote(idx, "line " + idx));
        Result result = new Result(score, "funny", "exchange", quotes, idxs[idxs.length - 1], "because", "none",
                false, "");
        return new Call(result, "{}", 100, 20, 5);
    }

    /** An AI verdict that quotes text which is not in the chat (the model made it up). */
    static Call inventedQuote(double score) {
        Result result = new Result(score, "funny", "single_quote", List.of(new Quote(10, "something never said")), 10,
                "because", "none", false, "");
        return new Call(result, "{}", 100, 20, 5);
    }

    static AdventEngine.Settings settings(List<String> channels, int attempts, Integer windows, long seed) {
        return new AdventEngine.Settings(channels, 2024, null, attempts, windows, 7.0, 1.0, false, false, seed);
    }

    /** A memory that lives in lists, and records what the engine wrote to it. */
    static class InMemoryAdventMemory implements AdventMemory {
        final List<PostedMoment> posted = new ArrayList<>();
        final List<CheckedSpan> checked = new ArrayList<>();
        final List<CheckedSpan> recordedChecked = new ArrayList<>();
        final List<PostedMoment> recordedPosted = new ArrayList<>();

        @Override
        public List<PostedMoment> posted() {
            return posted;
        }

        @Override
        public List<CheckedSpan> checked() {
            return checked;
        }

        @Override
        public void recordChecked(String channelId, long first, long last) {
            recordedChecked.add(new CheckedSpan(channelId, first, last));
        }

        @Override
        public void recordPosted(PostedMoment moment) {
            recordedPosted.add(moment);
        }
    }
}
