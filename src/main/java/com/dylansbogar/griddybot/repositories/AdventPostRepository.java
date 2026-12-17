package com.dylansbogar.griddybot.repositories;

import com.dylansbogar.griddybot.entities.AdventPost;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.UUID;

@Repository
public interface AdventPostRepository extends JpaRepository<AdventPost, UUID> {
    boolean existsByPostDateAndSlot(LocalDate postDate, int slot);

    /** Releases a slot that was reserved but whose Discord post failed, so it can be retried. */
    @Transactional
    void deleteByPostDateAndSlot(LocalDate postDate, int slot);
}
