package com.dylansbogar.griddybot.entities;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@Entity
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table(
        name = "drink_cracks",
        indexes = {
                @Index(name = "idx_drink_cracks_user_drink", columnList = "user_id, drink_key"),
                @Index(name = "idx_drink_cracks_drink_key", columnList = "drink_key"),
                @Index(name = "idx_drink_cracks_user_cracked_at", columnList = "user_id, cracked_at")
        }
)
public class DrinkCrack {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(name = "drink_name", nullable = false, length = 60)
    private String drinkName;

    @Column(name = "drink_key", nullable = false, length = 60)
    private String drinkKey;

    @Column(name = "cracked_at", nullable = false)
    private Instant crackedAt;
}
