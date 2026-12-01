package com.dylansbogar.griddybot.advent;

import com.dylansbogar.griddybot.advent.AdventMemory.CheckedSpan;
import com.dylansbogar.griddybot.advent.AdventMemory.PostedMoment;
import com.dylansbogar.griddybot.entities.AdventPost;
import com.dylansbogar.griddybot.repositories.AdventCheckedWindowRepository;
import com.dylansbogar.griddybot.repositories.AdventPostRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Integration tests for the Advent Calendar's database memory, against an in-memory H2 database (the real bot uses
 * Postgres). The datasource settings are given here so these tests need no environment variables.
 */
@DataJpaTest(properties = {
        // NON_KEYWORDS: other entities have columns named day/time/timestamp, which H2 would otherwise reject.
        "spring.datasource.url=jdbc:h2:mem:advent;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;NON_KEYWORDS=DAY,TIME,TIMESTAMP",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class AdventPersistenceTest {

    private static final LocalDate DEC_1 = LocalDate.of(2026, 12, 1);
    private static final LocalDate DEC_2 = LocalDate.of(2026, 12, 2);

    @Autowired
    private AdventPostRepository postRepo;
    @Autowired
    private AdventCheckedWindowRepository checkedRepo;

    private AdventPost post(LocalDate date) {
        return AdventPost.builder().postDate(date).channelId("c1").spanStart(1_000).spanEnd(2_000)
                .link("https://discord.com/channels/1/2/3").postedAt(Instant.now()).build();
    }

    @Test
    void aSavedPostMakesThatDayCountAsPosted() {
        postRepo.save(post(DEC_1));

        assertThat(postRepo.existsByPostDate(DEC_1)).isTrue();
        assertThat(postRepo.existsByPostDate(DEC_2)).isFalse();
    }

    @Test
    void theDatabaseItselfRefusesASecondPostForTheSameDay() {
        postRepo.saveAndFlush(post(DEC_1));

        assertThatThrownBy(() -> postRepo.saveAndFlush(post(DEC_1)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aReleasedDayCanBePostedAgain() {
        postRepo.saveAndFlush(post(DEC_1));

        postRepo.deleteByPostDate(DEC_1);

        assertThat(postRepo.existsByPostDate(DEC_1)).isFalse();
        postRepo.saveAndFlush(post(DEC_1)); // no longer a duplicate
    }

    @Test
    void releasingOneDayLeavesTheOthersAlone() {
        postRepo.saveAndFlush(post(DEC_1));
        postRepo.saveAndFlush(post(DEC_2));

        postRepo.deleteByPostDate(DEC_1);

        assertThat(postRepo.existsByPostDate(DEC_2)).isTrue();
    }

    @Test
    void theMemoryReadsBackWhatWasPostedAndChecked() {
        DbAdventMemory memory = new DbAdventMemory(postRepo, checkedRepo, DEC_1);

        memory.recordChecked("c1", 100, 200);
        memory.recordPosted(new PostedMoment("c1", 1_000, 2_000, "https://discord.com/channels/1/2/3"));
        postRepo.flush();

        assertThat(memory.checked()).containsExactly(new CheckedSpan("c1", 100, 200));
        assertThat(memory.posted()).containsExactly(
                new PostedMoment("c1", 1_000, 2_000, "https://discord.com/channels/1/2/3"));
    }

    @Test
    void checkedWindowsSavedByTheFirstRunAreIgnoredBecauseTheyWereNeverReallyEvaluated() {
        // The first run on 1 December saved windows even when the AI call failed. Those rows have no createdAt.
        checkedRepo.saveAndFlush(com.dylansbogar.griddybot.entities.AdventCheckedWindow.builder()
                .channelId("c1").spanStart(100).spanEnd(200).build());
        DbAdventMemory memory = new DbAdventMemory(postRepo, checkedRepo, DEC_1);

        assertThat(memory.checked()).isEmpty(); // so those windows can be tried again

        memory.recordChecked("c1", 300, 400);
        checkedRepo.flush();

        assertThat(memory.checked()).containsExactly(new CheckedSpan("c1", 300, 400)); // new rows count
    }

    @Test
    void recordingAPostStoresTodaysDateSoARestartKnowsItWasPosted() {
        new DbAdventMemory(postRepo, checkedRepo, DEC_1)
                .recordPosted(new PostedMoment("c1", 1_000, 2_000, "https://discord.com/x"));

        assertThat(postRepo.existsByPostDate(DEC_1)).isTrue();
    }

    @Test
    void theMemoryKeepsEveryDaysPostsSoMomentsAreNeverRepeated() {
        new DbAdventMemory(postRepo, checkedRepo, DEC_1).recordPosted(new PostedMoment("c1", 1, 2, "a"));
        new DbAdventMemory(postRepo, checkedRepo, DEC_2).recordPosted(new PostedMoment("c2", 3, 4, "b"));
        postRepo.flush();

        assertThat(new DbAdventMemory(postRepo, checkedRepo, LocalDate.of(2026, 12, 3)).posted())
                .containsExactlyInAnyOrder(new PostedMoment("c1", 1, 2, "a"), new PostedMoment("c2", 3, 4, "b"));
    }

}
