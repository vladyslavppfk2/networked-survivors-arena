package ua.diploma.survivors.backend.profile;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface ProfileRepository extends JpaRepository<PlayerProfile, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PlayerProfile p where p.userId = :userId")
    Optional<PlayerProfile> findForUpdate(UUID userId);

    @Query(value = "select unlockable_code from player_unlocks where user_id = :userId order by unlockable_code",
            nativeQuery = true)
    List<String> unlocks(UUID userId);

    /** Відкриває все, до чого гравець доріс; те, що вже відкрито, не чіпає. */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            insert into player_unlocks (user_id, unlockable_code)
            select :userId, code from unlockables where required_level <= :level
            on conflict do nothing""", nativeQuery = true)
    int unlockUpTo(UUID userId, int level);
}
