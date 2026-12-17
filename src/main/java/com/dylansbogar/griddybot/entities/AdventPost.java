package com.dylansbogar.griddybot.entities;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One GTNH Advent Calendar post. (postDate, slot) is unique: postDate is the Melbourne date it was posted for and slot
 * is which post of that day (1 = the 9am quote, 2 = the 12pm quote, 3 = the Christmas message), so the bot can never
 * post the same slot twice. The channel and time span identify the quoted conversation, so the same moment is never
 * posted again; the Christmas message quotes nothing, so its channel is null.
 */
@Data
@Entity
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table(name = "advent_posts", uniqueConstraints = @UniqueConstraint(name = "uk_advent_posts_date_slot",
        columnNames = {"post_date", "slot"}))
public class AdventPost {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "post_date", nullable = false)
    private LocalDate postDate;

    /**
     * Which post of the day. Rows from before there were two posts a day get 1 (they were all the 9am post): the
     * column default fills them in when ddl-auto adds the column.
     */
    @Builder.Default
    @Column(name = "slot", columnDefinition = "integer not null default 1")
    private int slot = 1;

    /** The channel the quoted messages came from (not necessarily the channel it was posted in). */
    private String channelId;

    /** Time span of the quoted messages, in epoch milliseconds. */
    private long spanStart;
    private long spanEnd;

    @Column(length = 1000)
    private String link;

    private Instant postedAt;
}
