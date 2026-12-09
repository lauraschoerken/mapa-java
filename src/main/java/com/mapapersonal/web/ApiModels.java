package com.mapapersonal.web;

import com.mapapersonal.model.Place;
import com.mapapersonal.model.SavedRoute;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public final class ApiModels {
    private ApiModels() {}
    public record Register(
        @NotBlank @Email @Size(max = 254) String email,
        @NotBlank @Size(min = 10, max = 72) String password,
        @NotBlank @Size(max = 80) String displayName) {}
    public record UserView(Long id, String email, String displayName, boolean admin) {}
    public record PlaceInput(
        @NotBlank @Size(max = 120) String name,
        @NotNull Place.Category category,
        @NotNull @Size(max = 500) String address,
        @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
        @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude,
        @NotNull Place.Status status,
        @NotNull @Size(max = 4000) String notes,
        boolean favorite, boolean recurrent,
        @Valid AddressParts addressParts, Long customCategoryId) {
        public PlaceInput(String name, Place.Category category, String address, Double latitude, Double longitude,
                          Place.Status status, String notes, boolean favorite, boolean recurrent) {
            this(name, category, address, latitude, longitude, status, notes, favorite, recurrent, null, null);
        }
    }
    public record AddressParts(
        @NotNull @Size(max = 150) String street,
        @NotNull @Size(max = 30) String number,
        @NotNull @Size(max = 100) String district,
        @NotNull @Size(max = 100) String city,
        @NotNull @Size(max = 100) String region,
        @NotNull @Size(max = 20) String postalCode,
        @NotNull @Size(max = 100) String country,
        @NotNull @Size(max = 500) String extra) {}
    public record CategoryInput(@NotBlank @Size(max = 60) String name) {}
    public record CategoryView(Long id, String name) {}
    public record VisitInput(
        @NotNull @PastOrPresent LocalDate visitedOn,
        @Min(1) @Max(10) int rating,
        @Min(1) @Max(10) Integer foodRating,
        @Min(1) @Max(10) Integer atmosphereRating,
        @Min(1) @Max(10) Integer serviceRating,
        @NotNull @Size(max = 250) String companions,
        @NotNull @Size(max = 4000) String notes,
        @DecimalMin("0") @Digits(integer = 8, fraction = 2) BigDecimal cost,
        boolean wouldReturn) {}
    public record AttachmentView(Long id, com.mapapersonal.service.impl.AttachmentService.Kind kind, String name,
                                 String contentType, long size, String url) {}
    public record VisitView(Long id, Long placeId, LocalDate visitedOn, int rating, Integer foodRating,
        Integer atmosphereRating, Integer serviceRating, String companions, String notes, BigDecimal cost,
        boolean wouldReturn, List<AttachmentView> attachments) {}
    public record RouteInput(
        @NotBlank @Size(max = 120) String name,
        @NotNull @Size(min = 2, max = 12) List<@NotNull Long> stopIds, SavedRoute.Mode mode) {
        public RouteInput(String name, List<Long> stopIds) { this(name, stopIds, SavedRoute.Mode.DRIVING); }
    }
    public record RouteView(Long id, String name, List<Long> stopIds, SavedRoute.Mode mode, boolean completed, String notes) {}
    public record RouteProgress(boolean completed, @NotNull @Size(max = 4000) String notes) {}
    public record Origin(
        @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
        @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude) {}
    public record Bounds(double south, double north, double west, double east) {}
    public record SearchResult(String name, String address, double latitude, double longitude,
                               Place.Category category, AddressParts addressParts, Bounds bounds) {}
    public record ReverseResult(String name, String address, Place.Category category, AddressParts addressParts) {
        public ReverseResult(String name, String address, Place.Category category) { this(name, address, category, null); }
    }
    public record Ratings(long visitCount, Double overall, Double food, Double atmosphere, Double service) {}
    public record PlaceView(Long id, String name, Place.Category category, String address,
                            double latitude, double longitude, Place.Status status, String notes,
                            boolean favorite, boolean recurrent, Ratings ratings, AddressParts addressParts,
                            Long customCategoryId, String customCategoryName, List<String> photos) {}
    public record GroupInput(@NotBlank @Size(max = 120) String name) {}
    public record PlaceEntry(@NotNull @Valid PlaceInput place, @Valid VisitInput visit,
                             @Positive Long groupId, @Positive Long groupPlaceId, boolean includeNotes,
                             @Size(max = 100) List<@NotNull @Positive Long> listIds, boolean includePhotos, boolean includeReceipts) {
        public PlaceEntry(PlaceInput place, VisitInput visit, Long groupId, Long groupPlaceId, boolean includeNotes, List<Long> listIds) {
            this(place, visit, groupId, groupPlaceId, includeNotes, listIds, false, false);
        }
        public PlaceEntry(PlaceInput place, VisitInput visit, Long groupId, Long groupPlaceId, boolean includeNotes) {
            this(place, visit, groupId, groupPlaceId, includeNotes, null);
        }
    }
    public record GroupPlaceInput(@NotNull @Positive Long placeId) {}
    public record PortablePlace(@NotNull @Valid PlaceInput place, @Size(max = 60) String customCategoryName) {}
    public record PortableRoute(@NotBlank @Size(max = 120) String name,
        @NotNull @Size(min = 2, max = 12) List<@NotNull @PositiveOrZero Integer> stopIndexes, @NotNull SavedRoute.Mode mode) {}
    public record ImportInput(@NotNull @Size(min = 1, max = 500) List<@NotNull @Valid PortablePlace> places,
                              @NotNull @Size(max = 100) List<@NotNull @Valid PortableRoute> routes,
                              @Size(max = 120) String listName) {
        public ImportInput(List<PortablePlace> places, List<PortableRoute> routes) { this(places, routes, null); }
    }
    public record ImportResult(int places, int routes) {}
    public record MapLinkInput(@NotBlank @Size(max = 4096) String url) {}
    public record MapLinkView(String url) {}
    public record JoinGroup(@NotBlank @Size(max = 64) String inviteCode) {}
    public record GroupView(Long id, String name, Long ownerId, String inviteCode, long memberCount) {}
    public record ShareInput(@Email @Size(max = 254) String recipientEmail, Long groupId, Long groupPlaceId,
                             boolean includeNotes, boolean includePhotos, boolean includeReceipts) {
        public ShareInput(String recipientEmail, Long groupId, Long groupPlaceId, boolean includeNotes) {
            this(recipientEmail, groupId, groupPlaceId, includeNotes, false, false);
        }
    }
    public record ReviewInput(
        @NotNull @PastOrPresent LocalDate visitedOn, @Min(1) @Max(10) int rating,
        @Min(1) @Max(10) Integer foodRating, @Min(1) @Max(10) Integer atmosphereRating,
        @Min(1) @Max(10) Integer serviceRating, @NotNull @Size(max = 4000) String notes, boolean wouldReturn) {}
    public record SharedReviewView(Long id, Long senderId, String senderName, Long recipientId, String recipientName,
        Long groupPlaceId, String name, Place.Category category, String categoryLabel, String address, double latitude, double longitude,
        LocalDate visitedOn, int rating, Integer foodRating, Integer atmosphereRating, Integer serviceRating,
        String notes, boolean wouldReturn, List<AttachmentView> attachments) {}
    public record GroupPlaceView(Long id, String name, Place.Category category, String categoryLabel, String address,
        double latitude, double longitude, Ratings ratings, List<SharedReviewView> reviews) {}
    public record Step(String instruction, double distance) {}
    public record Directions(double distance, double duration, List<List<Double>> coordinates, List<Step> steps) {}
}
