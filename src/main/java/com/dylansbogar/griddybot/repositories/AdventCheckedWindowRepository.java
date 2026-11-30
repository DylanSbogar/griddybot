package com.dylansbogar.griddybot.repositories;

import com.dylansbogar.griddybot.entities.AdventCheckedWindow;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface AdventCheckedWindowRepository extends JpaRepository<AdventCheckedWindow, UUID> {
}
