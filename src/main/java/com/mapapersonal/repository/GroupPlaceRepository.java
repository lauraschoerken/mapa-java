package com.mapapersonal.repository;

import com.mapapersonal.model.GroupPlace;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface GroupPlaceRepository extends JpaRepository<GroupPlace, Long> {
    List<GroupPlace> findByGroupIdOrderByIdDesc(Long groupId);
    Optional<GroupPlace> findByGroupIdAndSourcePlaceId(Long groupId, Long placeId);
    Optional<GroupPlace> findByIdAndGroupId(Long id, Long groupId);
}
