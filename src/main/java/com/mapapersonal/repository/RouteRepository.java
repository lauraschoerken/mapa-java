package com.mapapersonal.repository;

import com.mapapersonal.model.SavedRoute;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface RouteRepository extends JpaRepository<SavedRoute, Long> {
    List<SavedRoute> findByOwnerIdOrderByIdDesc(Long ownerId);
    Optional<SavedRoute> findByIdAndOwnerId(Long id, Long ownerId);
}
