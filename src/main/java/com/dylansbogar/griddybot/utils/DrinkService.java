package com.dylansbogar.griddybot.utils;

import com.dylansbogar.griddybot.entities.DrinkCrack;
import com.dylansbogar.griddybot.repositories.DrinkCrackRepository;
import com.dylansbogar.griddybot.repositories.DrinkCrackRepository.DrinkCountProjection;
import com.dylansbogar.griddybot.repositories.DrinkCrackRepository.UserCountProjection;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
public class DrinkService {
    public static final ZoneId DRINK_ZONE = ZoneId.of("Australia/Melbourne");
    private static final int MAX_NAME_LENGTH = 50;
    private static final int MAX_SUGGESTIONS = 25;
    private static final Pattern VALID_DRINK_NAME =
            Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} ._'&/+%()!-]{0,49}");

    private final DrinkCrackRepository drinkCrackRepo;
    private final Clock clock;

    @Autowired
    public DrinkService(DrinkCrackRepository drinkCrackRepo) {
        this(drinkCrackRepo, Clock.system(DRINK_ZONE));
    }

    public DrinkService(DrinkCrackRepository drinkCrackRepo, Clock clock) {
        this.drinkCrackRepo = drinkCrackRepo;
        this.clock = clock;
    }

    @Transactional
    public CrackOutcome crack(String userId, String rawDrinkName) {
        String cleanName = validateAndCleanName(rawDrinkName);
        String drinkKey = normalizeKey(cleanName);
        String canonicalName = drinkCrackRepo.findFirstByDrinkKeyOrderByCrackedAtAsc(drinkKey)
                .map(DrinkCrack::getDrinkName)
                .orElse(cleanName);

        Instant now = clock.instant();
        drinkCrackRepo.save(DrinkCrack.builder()
                .userId(userId)
                .drinkName(canonicalName)
                .drinkKey(drinkKey)
                .crackedAt(now)
                .build());

        Instant startOfToday = startOfToday();
        long userDrinkTotal = drinkCrackRepo.countByUserIdAndDrinkKey(userId, drinkKey);
        long userDrinkToday = drinkCrackRepo.countByUserIdAndDrinkKeyAndCrackedAtGreaterThanEqual(
                userId, drinkKey, startOfToday);
        long serverDrinkTotal = drinkCrackRepo.countByDrinkKey(drinkKey);
        long userAllDrinksTotal = drinkCrackRepo.countByUserId(userId);

        return new CrackOutcome(canonicalName, userDrinkTotal, userDrinkToday, serverDrinkTotal, userAllDrinksTotal);
    }

    @Transactional
    public UndoOutcome undoLastCrack(String userId) {
        DrinkCrack latest = drinkCrackRepo.findFirstByUserIdOrderByCrackedAtDesc(userId)
                .orElseThrow(() -> new IllegalArgumentException("You haven't cracked any drinks yet."));

        drinkCrackRepo.delete(latest);
        long remainingUserDrinkTotal = drinkCrackRepo.countByUserIdAndDrinkKey(userId, latest.getDrinkKey());
        return new UndoOutcome(latest.getDrinkName(), remainingUserDrinkTotal);
    }

    @Transactional(readOnly = true)
    public UserDrinkStats getUserStats(String userId) {
        List<DrinkCount> drinks = drinkCrackRepo.findUserDrinkCounts(userId).stream()
                .map(p -> new DrinkCount(p.getDrinkName(), p.getCount()))
                .toList();
        long totalAllTime = drinks.stream().mapToLong(DrinkCount::count).sum();
        long totalToday = drinkCrackRepo.countByUserIdAndCrackedAtGreaterThanEqual(userId, startOfToday());
        return new UserDrinkStats(drinks, totalAllTime, totalToday);
    }

    @Transactional(readOnly = true)
    public DrinkLeaderboard getDrinkLeaderboard(String rawDrinkName) {
        String cleanName = validateAndCleanName(rawDrinkName);
        String drinkKey = normalizeKey(cleanName);
        String canonicalName = drinkCrackRepo.findFirstByDrinkKeyOrderByCrackedAtAsc(drinkKey)
                .map(DrinkCrack::getDrinkName)
                .orElse(cleanName);

        List<UserCount> leaders = drinkCrackRepo.findDrinkLeaderboard(drinkKey).stream()
                .map(p -> new UserCount(p.getUserId(), p.getCount()))
                .toList();
        long serverTotal = leaders.stream().mapToLong(UserCount::count).sum();
        return new DrinkLeaderboard(canonicalName, leaders, serverTotal);
    }

    @Transactional(readOnly = true)
    public UserSpecificDrinkStats getUserDrinkStats(String userId, String rawDrinkName) {
        String cleanName = validateAndCleanName(rawDrinkName);
        String drinkKey = normalizeKey(cleanName);
        String canonicalName = drinkCrackRepo.findFirstByDrinkKeyOrderByCrackedAtAsc(drinkKey)
                .map(DrinkCrack::getDrinkName)
                .orElse(cleanName);

        long userTotal = drinkCrackRepo.countByUserIdAndDrinkKey(userId, drinkKey);
        long userToday = drinkCrackRepo.countByUserIdAndDrinkKeyAndCrackedAtGreaterThanEqual(
                userId, drinkKey, startOfToday());
        long serverTotal = drinkCrackRepo.countByDrinkKey(drinkKey);
        return new UserSpecificDrinkStats(canonicalName, userTotal, userToday, serverTotal);
    }

    @Transactional(readOnly = true)
    public ServerDrinkOverview getServerOverview() {
        List<DrinkCount> topDrinks = drinkCrackRepo.findAllDrinkCounts().stream()
                .map(p -> new DrinkCount(p.getDrinkName(), p.getCount()))
                .toList();
        List<UserCount> topDrinkers = drinkCrackRepo.findOverallLeaderboard().stream()
                .map(p -> new UserCount(p.getUserId(), p.getCount()))
                .toList();
        long totalCracks = topDrinks.stream().mapToLong(DrinkCount::count).sum();
        return new ServerDrinkOverview(topDrinks, topDrinkers, totalCracks);
    }

    @Transactional(readOnly = true)
    public List<String> suggestDrinks(String rawQuery) {
        String query = rawQuery == null ? "" : rawQuery.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        List<DrinkCountProjection> allDrinks = drinkCrackRepo.findAllDrinkCounts();
        if (query.isEmpty()) {
            return allDrinks.stream()
                    .limit(MAX_SUGGESTIONS)
                    .map(DrinkCountProjection::getDrinkName)
                    .toList();
        }

        List<String> prefixMatches = new ArrayList<>();
        List<String> containsMatches = new ArrayList<>();
        for (DrinkCountProjection drink : allDrinks) {
            String key = drink.getDrinkKey();
            if (key.startsWith(query)) {
                prefixMatches.add(drink.getDrinkName());
            } else if (key.contains(query)) {
                containsMatches.add(drink.getDrinkName());
            }
        }

        List<String> results = new ArrayList<>(Math.min(MAX_SUGGESTIONS, prefixMatches.size() + containsMatches.size()));
        for (String name : prefixMatches) {
            if (results.size() >= MAX_SUGGESTIONS) break;
            results.add(name);
        }
        for (String name : containsMatches) {
            if (results.size() >= MAX_SUGGESTIONS) break;
            results.add(name);
        }
        return results;
    }

    public static String validateAndCleanName(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("Give me a drink name to crack (e.g. `/crack Pepsi`).");
        }
        if (raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0) {
            throw new IllegalArgumentException(
                    "Use a single-line drink name of 1–50 characters (letters, numbers, spaces, and basic punctuation like `-`, `&`, `'`, `.`).");
        }
        String cleaned = raw.trim().replaceAll("\\s+", " ");
        if (cleaned.isEmpty()) {
            throw new IllegalArgumentException("Give me a drink name to crack (e.g. `/crack Pepsi`).");
        }
        if (cleaned.length() > MAX_NAME_LENGTH || !VALID_DRINK_NAME.matcher(cleaned).matches()) {
            throw new IllegalArgumentException(
                    "Use a drink name of 1–50 characters (letters, numbers, spaces, and basic punctuation like `-`, `&`, `'`, `.`).");
        }
        return cleaned;
    }

    static String normalizeKey(String cleanName) {
        return cleanName.toLowerCase(Locale.ROOT);
    }

    private Instant startOfToday() {
        return clock.instant()
                .atZone(DRINK_ZONE)
                .toLocalDate()
                .atStartOfDay(DRINK_ZONE)
                .toInstant();
    }

    public record CrackOutcome(
            String drinkName,
            long userDrinkTotal,
            long userDrinkToday,
            long serverDrinkTotal,
            long userAllDrinksTotal
    ) {}

    public record UndoOutcome(String drinkName, long remainingUserDrinkTotal) {}

    public record DrinkCount(String drinkName, long count) {}

    public record UserCount(String userId, long count) {}

    public record UserDrinkStats(List<DrinkCount> drinks, long totalAllTime, long totalToday) {}

    public record DrinkLeaderboard(String drinkName, List<UserCount> leaders, long serverTotal) {}

    public record UserSpecificDrinkStats(String drinkName, long userTotal, long userToday, long serverTotal) {}

    public record ServerDrinkOverview(List<DrinkCount> topDrinks, List<UserCount> topDrinkers, long totalCracks) {}
}
