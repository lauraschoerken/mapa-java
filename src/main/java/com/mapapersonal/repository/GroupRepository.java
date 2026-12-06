package com.mapapersonal.repository;

import com.mapapersonal.model.ReviewGroup;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface GroupRepository extends JpaRepository<ReviewGroup, Long> {
    Optional<ReviewGroup> findByInviteCode(String inviteCode);
    List<ReviewGroup> findByIdInOrderByIdDesc(List<Long> ids);
}
