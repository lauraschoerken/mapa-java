package com.mapapersonal.repository;

import com.mapapersonal.model.Visit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;

public interface VisitRepository extends JpaRepository<Visit, Long> {
    interface RatingSummary {
        Long getPlaceId();
        long getVisitCount();
        Double getOverall();
        Double getFood();
        Double getAtmosphere();
        Double getService();
    }
    @Query("""
        select v.placeId as placeId, count(v) as visitCount, avg(v.rating) as overall,
               avg(v.foodRating) as food, avg(v.atmosphereRating) as atmosphere,
               avg(v.serviceRating) as service
        from Visit v where v.placeId in (select p.id from Place p where p.ownerId = :ownerId)
        group by v.placeId
        """)
    List<RatingSummary> ratingsByOwner(@Param("ownerId") Long ownerId);
    List<Visit> findByPlaceIdOrderByVisitedOnDescIdDesc(Long placeId);
    Optional<Visit> findByIdAndPlaceId(Long id, Long placeId);
    void deleteByPlaceId(Long placeId);
}
