package com.mapapersonal.model;

import jakarta.persistence.*;

@Entity
@Table(name = "custom_categories")
public class CustomCategory {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    @Column(name = "owner_id") public Long ownerId;
    @Column(length = 60) public String name;
}
