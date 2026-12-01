package com.dylansbogar.griddybot.entities;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/**
 * The time span of a window of chat the GTNH Advent Calendar has already evaluated, so a later day doesn't spend an
 * AI call on the same stretch of chat again.
 */
@Data
@Entity
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table(name = "advent_checked_windows")
public class AdventCheckedWindow {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private String channelId;

    /** First and last message of the window, in epoch milliseconds. */
    private long spanStart;
    private long spanEnd;

    /**
     * When the window was evaluated. Rows with no value are from before this column existed: the first run on
     * 1 December 2026 saved windows even when the AI call had failed, so those rows don't mean "evaluated" and are
     * ignored.
     */
    private Instant createdAt;
}
