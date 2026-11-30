package com.dylansbogar.griddybot.advent;

import java.util.List;

/**
 * What the Advent Calendar remembers between days, so it never posts the same moment twice and never spends an AI
 * call re-checking chat it has already looked at. The live bot keeps this in Postgres; the debug tool keeps it in
 * local files (and only writes when asked to).
 */
public interface AdventMemory {

    /** A moment that was posted: the channel and the time span (epoch millis) of its quoted messages. */
    record PostedMoment(String channelId, long start, long end, String link) {}

    /** The time span (epoch millis) of a window that has already been evaluated. */
    record CheckedSpan(String channelId, long start, long end) {}

    List<PostedMoment> posted();

    List<CheckedSpan> checked();

    void recordChecked(String channelId, long first, long last);

    void recordPosted(PostedMoment moment);
}
