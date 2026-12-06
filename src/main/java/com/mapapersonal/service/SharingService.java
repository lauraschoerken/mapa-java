package com.mapapersonal.service;

import java.util.List;
import static com.mapapersonal.web.ApiModels.*;

public interface SharingService {
    List<GroupView> groups(String email);
    GroupView createGroup(String email, GroupInput input);
    GroupView joinGroup(String email, JoinGroup input);
    GroupView renewInvite(String email, Long groupId);
    void leaveGroup(String email, Long groupId);
    void deleteGroup(String email, Long groupId);
    List<GroupPlaceView> groupPlaces(String email, Long groupId);
    Long addPlace(String email, Long groupId, Long placeId, Long targetId);
    List<SharedReviewView> shared(String email);
    SharedReviewView shareVisit(String email, Long placeId, Long visitId, ShareInput input);
    SharedReviewView addReview(String email, Long groupId, Long placeId, ReviewInput input);
    void deleteReview(String email, Long reviewId);
}
