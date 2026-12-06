package com.mapapersonal.repository;

import com.mapapersonal.model.CustomCategory;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface CategoryRepository extends JpaRepository<CustomCategory, Long> {
    List<CustomCategory> findByOwnerIdOrderByNameAsc(Long ownerId);
    Optional<CustomCategory> findByIdAndOwnerId(Long id, Long ownerId);
    boolean existsByOwnerIdAndNameIgnoreCase(Long ownerId, String name);
}
