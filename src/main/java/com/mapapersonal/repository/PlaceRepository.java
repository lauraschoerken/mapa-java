package com.mapapersonal.repository;

import com.mapapersonal.model.Place;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface PlaceRepository extends JpaRepository<Place, Long> {
    boolean existsByCustomCategoryId(Long categoryId);
    List<Place> findByOwnerIdOrderByIdDesc(Long ownerId);
    Optional<Place> findByIdAndOwnerId(Long id, Long ownerId);
}
