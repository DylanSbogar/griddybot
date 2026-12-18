package com.dylansbogar.griddybot.repositories;

import com.dylansbogar.griddybot.entities.DrinkCrack;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DrinkCrackRepository extends JpaRepository<DrinkCrack, UUID> {
    long countByUserIdAndDrinkKey(String userId, String drinkKey);

    long countByUserIdAndDrinkKeyAndCrackedAtGreaterThanEqual(String userId, String drinkKey, Instant since);

    long countByDrinkKey(String drinkKey);

    long countByUserId(String userId);

    long countByUserIdAndCrackedAtGreaterThanEqual(String userId, Instant since);

    Optional<DrinkCrack> findFirstByDrinkKeyOrderByCrackedAtAsc(String drinkKey);

    Optional<DrinkCrack> findFirstByUserIdOrderByCrackedAtDesc(String userId);

    @Query("""
            SELECT d.drinkKey AS drinkKey, MIN(d.drinkName) AS drinkName, COUNT(d) AS count
            FROM DrinkCrack d
            WHERE d.userId = :userId
            GROUP BY d.drinkKey
            ORDER BY COUNT(d) DESC, MIN(d.drinkName) ASC
            """)
    List<DrinkCountProjection> findUserDrinkCounts(@Param("userId") String userId);

    @Query("""
            SELECT d.userId AS userId, COUNT(d) AS count
            FROM DrinkCrack d
            WHERE d.drinkKey = :drinkKey
            GROUP BY d.userId
            ORDER BY COUNT(d) DESC, d.userId ASC
            """)
    List<UserCountProjection> findDrinkLeaderboard(@Param("drinkKey") String drinkKey);

    @Query("""
            SELECT d.drinkKey AS drinkKey, MIN(d.drinkName) AS drinkName, COUNT(d) AS count
            FROM DrinkCrack d
            GROUP BY d.drinkKey
            ORDER BY COUNT(d) DESC, MIN(d.drinkName) ASC
            """)
    List<DrinkCountProjection> findAllDrinkCounts();

    @Query("""
            SELECT d.userId AS userId, COUNT(d) AS count
            FROM DrinkCrack d
            GROUP BY d.userId
            ORDER BY COUNT(d) DESC, d.userId ASC
            """)
    List<UserCountProjection> findOverallLeaderboard();

    interface DrinkCountProjection {
        String getDrinkKey();

        String getDrinkName();

        long getCount();
    }

    interface UserCountProjection {
        String getUserId();

        long getCount();
    }
}
