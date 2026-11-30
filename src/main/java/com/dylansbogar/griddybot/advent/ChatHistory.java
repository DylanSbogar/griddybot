package com.dylansbogar.griddybot.advent;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Where the Advent Calendar reads chat history from. The live bot and the debug script use Discord (JdaChatHistory);
 * tests use an in-memory fake, so the algorithm can be tested without Discord.
 */
public interface ChatHistory {

    /** A channel that can be scanned. */
    record Channel(String id, String name, OffsetDateTime created) {}

    /** One message, with everything the algorithm needs and nothing else. */
    record ChatMessage(String id, String channelId, String authorId, String authorName, boolean bot, boolean system,
                       String text, List<String> attachmentNames, OffsetDateTime time, String replyToId,
                       String jumpUrl) {}

    Optional<Channel> channel(String channelId);

    /** Up to 100 messages around the given time (epoch millis), oldest first. */
    List<ChatMessage> around(String channelId, long epochMillis);
}
