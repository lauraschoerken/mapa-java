package com.mapapersonal.service.impl;

import com.mapapersonal.model.*;
import com.mapapersonal.repository.*;
import com.mapapersonal.service.AtlasService;
import com.mapapersonal.service.SharingService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import static com.mapapersonal.web.ApiModels.*;

@Service
@Transactional
public class SharingServiceImpl implements SharingService {
    private final UserRepository users;
    private final AtlasService atlas;
    private final GroupRepository groups;
    private final MemberRepository members;
    private final GroupPlaceRepository places;
    private final SharedReviewRepository reviews;
    private final AttachmentService media;
    public SharingServiceImpl(UserRepository users, AtlasService atlas, GroupRepository groups, MemberRepository members,
                              GroupPlaceRepository places, SharedReviewRepository reviews, AttachmentService media) {
        this.users = users; this.atlas = atlas; this.groups = groups; this.members = members; this.places = places; this.reviews = reviews;
        this.media = media;
    }
    private ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "No se ha encontrado el recurso"); }
    private Long owner(String email) { return users.findByEmail(email).orElseThrow(this::notFound).id; }
    private ReviewGroup member(Long userId, Long groupId) {
        members.findByGroupIdAndUserId(groupId, userId).orElseThrow(this::notFound);
        return groups.findById(groupId).orElseThrow(this::notFound);
    }
    private ReviewGroup owned(Long userId, Long groupId) {
        ReviewGroup group = member(userId, groupId);
        if (!group.ownerId.equals(userId)) { throw notFound(); }
        return group;
    }
    private String invite() { return (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""); }
    private GroupView view(ReviewGroup group, Long userId) {
        return new GroupView(group.id, group.name, group.ownerId, group.ownerId.equals(userId) ? group.inviteCode : null,
            members.countByGroupId(group.id));
    }
    public List<GroupView> groups(String email) {
        Long userId = owner(email);
        List<Long> ids = members.findByUserId(userId).stream().map(item -> item.groupId).toList();
        return groups.findByIdInOrderByIdDesc(ids).stream().map(group -> view(group, userId)).toList();
    }
    public GroupView createGroup(String email, GroupInput input) {
        Long userId = owner(email);
        ReviewGroup group = new ReviewGroup(); group.ownerId = userId; group.name = input.name().trim(); group.inviteCode = invite();
        groups.save(group);
        GroupMember membership = new GroupMember(); membership.groupId = group.id; membership.userId = userId; members.save(membership);
        return view(group, userId);
    }
    public GroupView joinGroup(String email, JoinGroup input) {
        Long userId = owner(email);
        ReviewGroup group = groups.findByInviteCode(input.inviteCode().trim()).orElseThrow(() ->
            new ResponseStatusException(HttpStatus.NOT_FOUND, "La invitación no existe o ha caducado"));
        if (members.findByGroupIdAndUserId(group.id, userId).isEmpty()) {
            GroupMember membership = new GroupMember(); membership.groupId = group.id; membership.userId = userId; members.save(membership);
        }
        return view(group, userId);
    }
    public GroupView renewInvite(String email, Long groupId) {
        Long userId = owner(email); ReviewGroup group = owned(userId, groupId);
        group.inviteCode = invite(); groups.save(group); return view(group, userId);
    }
    public void leaveGroup(String email, Long groupId) {
        Long userId = owner(email); ReviewGroup group = member(userId, groupId);
        if (group.ownerId.equals(userId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "El creador debe eliminar el grupo en lugar de abandonarlo");
        }
        members.delete(members.findByGroupIdAndUserId(groupId, userId).orElseThrow(this::notFound));
    }
    public void deleteGroup(String email, Long groupId) { var group = owned(owner(email), groupId); media.removingGroup(groupId); groups.delete(group); }
    private SharedReviewView view(SharedReview review) {
        return new SharedReviewView(review.id, review.senderId, users.findById(review.senderId).orElseThrow(this::notFound).displayName,
            review.recipientId, review.recipientId == null ? null : users.findById(review.recipientId).orElseThrow(this::notFound).displayName,
            review.groupPlaceId, review.name, review.category, review.categoryLabel, review.address, review.latitude, review.longitude, review.visitedOn,
            review.rating, review.foodRating, review.atmosphereRating, review.serviceRating, review.notes, review.wouldReturn, media.shared(review.id));
    }
    public List<SharedReviewView> shared(String email) {
        Long userId = owner(email);
        return reviews.findBySenderIdOrRecipientIdOrderByIdDesc(userId, userId).stream().map(this::view).toList();
    }
    private Double average(List<SharedReview> items, Function<SharedReview, Number> value) {
        List<Number> values = items.stream().map(value).filter(Objects::nonNull).toList();
        return values.isEmpty() ? null : values.stream().mapToDouble(Number::doubleValue).average().orElseThrow();
    }
    public List<GroupPlaceView> groupPlaces(String email, Long groupId) {
        member(owner(email), groupId);
        List<GroupPlace> groupPlaces = places.findByGroupIdOrderByIdDesc(groupId);
        Map<Long, List<SharedReview>> summaries = reviews.findByGroupPlaceIdInOrderByIdDesc(groupPlaces.stream().map(place -> place.id).toList())
            .stream().collect(Collectors.groupingBy(review -> review.groupPlaceId));
        return groupPlaces.stream().map(place -> {
            List<SharedReview> items = summaries.getOrDefault(place.id, List.of());
            Ratings ratings = new Ratings(items.size(), average(items, review -> review.rating), average(items, review -> review.foodRating),
                average(items, review -> review.atmosphereRating), average(items, review -> review.serviceRating));
            return new GroupPlaceView(place.id, place.name, place.category, place.categoryLabel, place.address, place.latitude, place.longitude,
                ratings, items.stream().map(this::view).toList());
        }).toList();
    }
    private String category(Place place, String email) {
        if (place.customCategoryId != null) {
            return atlas.categories(email).stream().filter(item -> item.id().equals(place.customCategoryId)).findFirst().orElseThrow(this::notFound).name();
        }
        return switch (place.category) {
            case BAR -> "Bar"; case RESTAURANT -> "Restaurante"; case CAFE -> "Café"; case NATURE -> "Naturaleza";
            case CULTURE -> "Cultura"; case SUPERMARKET -> "Supermercado"; case SHOP -> "Tienda";
            case CINEMA -> "Cine"; case THEATRE -> "Teatro"; case HOTEL -> "Alojamiento"; default -> "Otro";
        };
    }
    private void location(SharedReview review, String name, Place.Category category, String categoryLabel, String address, double latitude, double longitude) {
        review.name = name; review.category = category; review.categoryLabel = categoryLabel; review.address = address; review.latitude = latitude; review.longitude = longitude;
    }
    private void rating(SharedReview review, ReviewInput input) {
        review.visitedOn = input.visitedOn(); review.rating = input.rating(); review.foodRating = input.foodRating();
        review.atmosphereRating = input.atmosphereRating(); review.serviceRating = input.serviceRating();
        review.notes = input.notes(); review.wouldReturn = input.wouldReturn();
    }
    public Long addPlace(String email, Long groupId, Long placeId, Long targetId) {
        member(owner(email), groupId);
        Place place = atlas.place(email, placeId);
        if (targetId != null) {
            return places.findByIdAndGroupId(targetId, groupId).orElseThrow(this::notFound).id;
        }
        return places.findByGroupIdAndSourcePlaceId(groupId, placeId).orElseGet(() -> {
            GroupPlace created = new GroupPlace(); created.groupId = groupId; created.sourcePlaceId = placeId;
            created.name = place.name; created.category = place.category; created.categoryLabel = category(place, email);
            created.address = place.address; created.latitude = place.latitude; created.longitude = place.longitude;
            return places.save(created);
        }).id;
    }
    public SharedReviewView shareVisit(String email, Long placeId, Long visitId, ShareInput input) {
        Long userId = owner(email);
        Place place = atlas.place(email, placeId);
        Visit visit = atlas.visits(email, placeId).stream().filter(item -> item.id.equals(visitId)).findFirst().orElseThrow(this::notFound);
        boolean direct = input.recipientEmail() != null && !input.recipientEmail().isBlank();
        if (direct == (input.groupId() != null) || (direct && input.groupPlaceId() != null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Elige un usuario o un grupo, no ambos");
        }
        SharedReview review = new SharedReview(); review.senderId = userId;
        location(review, place.name, place.category, category(place, email), place.address, place.latitude, place.longitude);
        rating(review, new ReviewInput(visit.visitedOn, visit.rating, visit.foodRating, visit.atmosphereRating,
            visit.serviceRating, input.includeNotes() ? visit.notes : "", visit.wouldReturn));
        if (direct) {
            review.recipientId = users.findByEmail(input.recipientEmail().trim().toLowerCase(Locale.ROOT)).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "No hay un usuario registrado con ese correo")).id;
            if (review.recipientId.equals(userId)) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Elige otro usuario para compartir"); }
        } else {
            GroupPlace target = places.findById(addPlace(email, input.groupId(), placeId, input.groupPlaceId())).orElseThrow(this::notFound);
            review.groupPlaceId = target.id;
            location(review, target.name, target.category, target.categoryLabel, target.address, target.latitude, target.longitude);
        }
        reviews.saveAndFlush(review);
        media.share(visit.id, review.id, input.includePhotos(), input.includeReceipts());
        return view(review);
    }
    public SharedReviewView addReview(String email, Long groupId, Long placeId, ReviewInput input) {
        Long userId = owner(email); member(userId, groupId);
        GroupPlace place = places.findByIdAndGroupId(placeId, groupId).orElseThrow(this::notFound);
        SharedReview review = new SharedReview(); review.senderId = userId; review.groupPlaceId = place.id;
        location(review, place.name, place.category, place.categoryLabel, place.address, place.latitude, place.longitude); rating(review, input);
        return view(reviews.save(review));
    }
    public void deleteReview(String email, Long reviewId) {
        Long userId = owner(email);
        SharedReview review = reviews.findById(reviewId).orElseThrow(this::notFound);
        if (!review.senderId.equals(userId)) {
            if (review.groupPlaceId == null) { throw notFound(); }
            GroupPlace place = places.findById(review.groupPlaceId).orElseThrow(this::notFound);
            owned(userId, place.groupId);
        }
        media.removingReview(reviewId);
        reviews.delete(review);
    }
}
