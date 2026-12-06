package com.mapapersonal.model;

import jakarta.persistence.*;

@Entity
@Table(name = "group_members")
public class GroupMember {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    @Column(name = "group_id") public Long groupId;
    @Column(name = "user_id") public Long userId;
}
