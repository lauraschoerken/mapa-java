package com.mapapersonal.model;

import jakarta.persistence.*;

@Entity
@Table(name = "group_places")
public class GroupPlace {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    @Column(name = "group_id") public Long groupId;
    @Column(name = "source_place_id") public Long sourcePlaceId;
    public String name;
    @Enumerated(EnumType.STRING) public Place.Category category;
    @Column(name = "category_label", length = 60) public String categoryLabel;
    @Column(length = 500) public String address;
    public double latitude;
    public double longitude;
}
