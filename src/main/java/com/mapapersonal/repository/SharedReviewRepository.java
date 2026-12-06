package com.mapapersonal.repository;

import com.mapapersonal.model.SharedReview;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface SharedReviewRepository extends JpaRepository<SharedReview, Long> {
    List<SharedReview> findBySenderIdOrRecipientIdOrderByIdDesc(Long senderId, Long recipientId);
    List<SharedReview> findByGroupPlaceIdInOrderByIdDesc(List<Long> placeIds);
}
