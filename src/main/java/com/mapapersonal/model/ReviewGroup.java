package com.mapapersonal.model;

import jakarta.persistence.*;

@Entity
@Table(name = "review_groups")
public class ReviewGroup {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    @Column(name = "owner_id") public Long ownerId;
    public String name;
    @Column(name = "invite_code", length = 64) public String inviteCode;
}
