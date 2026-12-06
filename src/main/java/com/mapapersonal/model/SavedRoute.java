package com.mapapersonal.model;

import jakarta.persistence.*;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "saved_routes")
public class SavedRoute {
    public enum Mode { DRIVING, WALKING }
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;
    @Column(name = "owner_id")
    public Long ownerId;
    public String name;
    public boolean completed;
    public String notes = "";
    @Enumerated(EnumType.STRING)
    public Mode mode = Mode.DRIVING;
    @ElementCollection
    @CollectionTable(name = "route_stops", joinColumns = @JoinColumn(name = "route_id"))
    @OrderColumn(name = "stop_order")
    @Column(name = "place_id")
    public List<Long> stopIds = new ArrayList<>();
}
