package com.mapapersonal.model;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;

@Entity
@Table(name = "visits")
public class Visit {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;
    @Column(name = "place_id")
    public Long placeId;
    public LocalDate visitedOn;
    public int rating;
    public Integer foodRating;
    public Integer atmosphereRating;
    public Integer serviceRating;
    public String companions;
    @Column(length = 4000)
    public String notes;
    @Column(precision = 10, scale = 2)
    public BigDecimal cost;
    public boolean wouldReturn;
}
