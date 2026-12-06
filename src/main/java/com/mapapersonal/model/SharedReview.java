package com.mapapersonal.model;

import jakarta.persistence.*;
import java.time.LocalDate;

@Entity
@Table(name = "shared_reviews")
public class SharedReview {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    @Column(name = "sender_id") public Long senderId;
    @Column(name = "recipient_id") public Long recipientId;
    @Column(name = "group_place_id") public Long groupPlaceId;
    public String name;
    @Enumerated(EnumType.STRING) public Place.Category category;
    @Column(name = "category_label", length = 60) public String categoryLabel;
    @Column(length = 500) public String address;
    public double latitude;
    public double longitude;
    @Column(name = "visited_on") public LocalDate visitedOn;
    public int rating;
    @Column(name = "food_rating") public Integer foodRating;
    @Column(name = "atmosphere_rating") public Integer atmosphereRating;
    @Column(name = "service_rating") public Integer serviceRating;
    @Column(length = 4000) public String notes;
    @Column(name = "would_return") public boolean wouldReturn;
}
