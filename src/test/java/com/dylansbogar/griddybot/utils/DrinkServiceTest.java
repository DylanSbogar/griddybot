package com.dylansbogar.griddybot.utils;

import com.dylansbogar.griddybot.repositories.DrinkCrackRepository;
import com.dylansbogar.griddybot.utils.DrinkService.CrackOutcome;
import com.dylansbogar.griddybot.utils.DrinkService.DrinkCount;
import com.dylansbogar.griddybot.utils.DrinkService.DrinkLeaderboard;
import com.dylansbogar.griddybot.utils.DrinkService.ServerDrinkOverview;
import com.dylansbogar.griddybot.utils.DrinkService.UndoOutcome;
import com.dylansbogar.griddybot.utils.DrinkService.UserCount;
import com.dylansbogar.griddybot.utils.DrinkService.UserDrinkStats;
import com.dylansbogar.griddybot.utils.DrinkService.UserSpecificDrinkStats;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:drinks;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;NON_KEYWORDS=DAY,TIME,TIMESTAMP",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DrinkServiceTest {

    @Autowired
    private DrinkCrackRepository repo;

    private DrinkService serviceAt(AtomicReference<Instant> currentTime) {
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return DrinkService.DRINK_ZONE;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return currentTime.get();
            }
        };
        return new DrinkService(repo, mutableClock);
    }

    private static Instant melbourneTime(int year, int month, int day, int hour, int minute) {
        return ZonedDateTime.of(year, month, day, hour, minute, 0, 0, DrinkService.DRINK_ZONE).toInstant();
    }

    @Test
    void cracksCaseInsensitivelyAndPreservesCanonicalDrinkName() {
        AtomicReference<Instant> now = new AtomicReference<>(melbourneTime(2026, 12, 18, 14, 0));
        DrinkService service = serviceAt(now);

        CrackOutcome first = service.crack("user1", "  Pepsi   Max ");
        now.set(melbourneTime(2026, 12, 18, 15, 0));
        CrackOutcome second = service.crack("user1", "pepsi max");
        now.set(melbourneTime(2026, 12, 18, 16, 0));
        CrackOutcome otherUser = service.crack("user2", "PEPSI MAX");

        assertThat(first).isEqualTo(new CrackOutcome("Pepsi Max", 1, 1, 1, 1));
        assertThat(second).isEqualTo(new CrackOutcome("Pepsi Max", 2, 2, 2, 2));
        assertThat(otherUser).isEqualTo(new CrackOutcome("Pepsi Max", 1, 1, 3, 1));
    }

    @Test
    void countsTodaySeparatelyFromPreviousDaysInMelbourneTimezone() {
        AtomicReference<Instant> now = new AtomicReference<>(melbourneTime(2026, 12, 17, 23, 55));
        DrinkService service = serviceAt(now);

        service.crack("user1", "Pepsi");

        // Five minutes later, just after midnight Melbourne time
        now.set(melbourneTime(2026, 12, 18, 0, 5));
        CrackOutcome afterMidnight = service.crack("user1", "Pepsi");

        assertThat(afterMidnight.userDrinkTotal()).isEqualTo(2);
        assertThat(afterMidnight.userDrinkToday()).isEqualTo(1);
    }

    @Test
    void undoRemovesOnlyTheUsersMostRecentCrack() {
        AtomicReference<Instant> now = new AtomicReference<>(melbourneTime(2026, 12, 18, 12, 0));
        DrinkService service = serviceAt(now);

        service.crack("user1", "Pepsi");
        now.set(melbourneTime(2026, 12, 18, 12, 5));
        service.crack("user1", "Pepsi");
        now.set(melbourneTime(2026, 12, 18, 12, 10));
        service.crack("user2", "Solo");
        now.set(melbourneTime(2026, 12, 18, 12, 15));
        service.crack("user1", "Coke Zero");

        UndoOutcome undoneFirst = service.undoLastCrack("user1");
        assertThat(undoneFirst).isEqualTo(new UndoOutcome("Coke Zero", 0));

        UndoOutcome undoneSecond = service.undoLastCrack("user1");
        assertThat(undoneSecond).isEqualTo(new UndoOutcome("Pepsi", 1));

        assertThat(service.getUserStats("user2").totalAllTime()).isEqualTo(1);

        assertThatThrownBy(() -> service.undoLastCrack("nobody"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("haven't cracked");
    }

    @Test
    void aggregatesUserStatsDrinkLeaderboardAndServerOverview() {
        AtomicReference<Instant> now = new AtomicReference<>(melbourneTime(2026, 12, 17, 20, 0));
        DrinkService service = serviceAt(now);

        service.crack("u1", "Pepsi");
        now.set(melbourneTime(2026, 12, 18, 10, 0));
        service.crack("u1", "Pepsi");
        now.set(melbourneTime(2026, 12, 18, 10, 5));
        service.crack("u1", "Solo");
        now.set(melbourneTime(2026, 12, 18, 10, 10));
        service.crack("u2", "Pepsi");
        now.set(melbourneTime(2026, 12, 18, 10, 15));
        service.crack("u2", "Pepsi");
        now.set(melbourneTime(2026, 12, 18, 10, 20));
        service.crack("u2", "Pepsi");
        now.set(melbourneTime(2026, 12, 18, 10, 25));
        service.crack("u2", "VB");

        UserDrinkStats u1Stats = service.getUserStats("u1");
        assertThat(u1Stats.totalAllTime()).isEqualTo(3);
        assertThat(u1Stats.totalToday()).isEqualTo(2);
        assertThat(u1Stats.drinks()).containsExactly(
                new DrinkCount("Pepsi", 2),
                new DrinkCount("Solo", 1)
        );

        DrinkLeaderboard pepsiBoard = service.getDrinkLeaderboard("pepsi");
        assertThat(pepsiBoard.drinkName()).isEqualTo("Pepsi");
        assertThat(pepsiBoard.serverTotal()).isEqualTo(5);
        assertThat(pepsiBoard.leaders()).containsExactly(
                new UserCount("u2", 3),
                new UserCount("u1", 2)
        );

        UserSpecificDrinkStats u1Pepsi = service.getUserDrinkStats("u1", "PEPSI");
        assertThat(u1Pepsi).isEqualTo(new UserSpecificDrinkStats("Pepsi", 2, 1, 5));

        ServerDrinkOverview overview = service.getServerOverview();
        assertThat(overview.totalCracks()).isEqualTo(7);
        assertThat(overview.topDrinks()).containsExactly(
                new DrinkCount("Pepsi", 5),
                new DrinkCount("Solo", 1),
                new DrinkCount("VB", 1)
        );
        assertThat(overview.topDrinkers()).containsExactly(
                new UserCount("u2", 4),
                new UserCount("u1", 3)
        );
    }

    @Test
    void suggestsDrinksByPrefixThenSubstringOrderedByPopularityAndCappedAt25() {
        AtomicReference<Instant> now = new AtomicReference<>(melbourneTime(2026, 12, 18, 10, 0));
        DrinkService service = serviceAt(now);

        service.crack("u1", "Dr. Pepper");
        service.crack("u1", "Dr. Pepper");
        service.crack("u1", "Dr. Pepper");
        service.crack("u1", "Pepsi Max");
        service.crack("u1", "Pepsi Max");
        service.crack("u1", "Pepsi");
        service.crack("u1", "Solo");

        assertThat(service.suggestDrinks("pep"))
                .containsExactly("Pepsi Max", "Pepsi", "Dr. Pepper");

        assertThat(service.suggestDrinks(""))
                .containsExactly("Dr. Pepper", "Pepsi Max", "Pepsi", "Solo");

        for (int i = 1; i <= 30; i++) {
            service.crack("u1", "Drink " + i);
        }
        List<String> suggestions = service.suggestDrinks("");
        assertThat(suggestions).hasSize(25);
    }

    @Test
    void validatesDrinkNamesCleanly() {
        assertThat(DrinkService.validateAndCleanName("  Dr.   Pepper  ")).isEqualTo("Dr. Pepper");
        assertThat(DrinkService.validateAndCleanName("Jack & Coke")).isEqualTo("Jack & Coke");
        assertThat(DrinkService.validateAndCleanName("4X Gold")).isEqualTo("4X Gold");
        assertThat(DrinkService.validateAndCleanName("Kirin 5% (Can)")).isEqualTo("Kirin 5% (Can)");

        assertThatThrownBy(() -> DrinkService.validateAndCleanName("   "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DrinkService.validateAndCleanName("a".repeat(51)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DrinkService.validateAndCleanName("<@12345>"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DrinkService.validateAndCleanName("Pepsi\nMax"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
