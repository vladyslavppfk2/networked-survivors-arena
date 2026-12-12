package ua.diploma.survivors.backend.match;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface ParticipantRepository extends JpaRepository<ParticipantEntity, ParticipantEntity.Key> {

    List<ParticipantEntity> findByMatchIdOrderBySlotIndex(UUID matchId);
}
