package com.mapapersonal.model;

import jakarta.persistence.*;

@Entity
@Table(name = "places")
public class Place {
    public enum Status { WANT_TO_GO, VISITED }
    public enum Category { BAR, RESTAURANT, CAFE, NATURE, CULTURE, SUPERMARKET, SHOP, CINEMA, THEATRE, HOTEL, OTHER, CUSTOM }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;
    @Column(name = "owner_id", nullable = false)
    public Long ownerId;
    public String name;
    @Enumerated(EnumType.STRING)
    public Category category;
    public String address;
    @Column(length = 150) public String street = "";
    @Column(name = "street_number", length = 30) public String streetNumber = "";
    @Column(length = 100) public String district = "";
    @Column(length = 100) public String city = "";
    @Column(length = 100) public String region = "";
    @Column(name = "postal_code", length = 20) public String postalCode = "";
    @Column(length = 100) public String country = "";
    @Column(name = "address_extra", length = 500) public String addressExtra = "";
    @Column(name = "custom_category_id") public Long customCategoryId;
    public double latitude;
    public double longitude;
    @Enumerated(EnumType.STRING)
    public Status status;
    @Column(length = 4000)
    public String notes;
    public boolean favorite;
    public boolean recurrent;
}
