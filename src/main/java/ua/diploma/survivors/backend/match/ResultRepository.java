package ua.diploma.survivors.backend.match;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface ResultRepository extends JpaRepository<ResultEntity, UUID> {
}
