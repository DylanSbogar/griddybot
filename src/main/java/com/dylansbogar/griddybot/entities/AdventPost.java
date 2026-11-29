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
 * One GTNH Advent Calendar post. postDate (the Melbourne date it was posted for) is unique, so the bot can never
 * post twice for the same day. The channel and time span identify the quoted conversation, so the same moment is
 * never posted again on another day.
 */
@Data
@Entity
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table(name = "advent_posts")
public class AdventPost {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(unique = true, nullable = false)
    private LocalDate postDate;

    /** The channel the quoted messages came from (not necessarily the channel it was posted in). */
    private String channelId;

    /** Time span of the quoted messages, in epoch milliseconds. */
    private long spanStart;
    private long spanEnd;

    @Column(length = 1000)
    private String link;

    private Instant postedAt;
}
