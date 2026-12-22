package com.ssafy.planner.service;

import com.ssafy.planner.config.TripSharingProperties;
import com.ssafy.planner.dto.TripMemberListResponse;
import com.ssafy.planner.dto.TripMemberResponse;
import com.ssafy.planner.dto.TripSharingStatusResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.ChatRepository;
import com.ssafy.planner.repository.TripSharingRepository;

import java.time.Clock;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 여행 멤버 보기, 나가기, 내보내기(결정 D48). 기능이 꺼져 있어도 동작한다(이미 있던 멤버를 정리할 수 있게).
 * 멤버를 바꾸는 작업은 모두 여행 행을 먼저 잠근다. 같은 여행의 수락, 나가기, 내보내기, 삭제는 차례로 처리된다.
 */
@Service
public class TripSharingService {
    private final TripSharingProperties properties;
    private final TripSharingRepository repository;
    private final ChatRepository chatRepository;
    private final TripAccess tripAccess;
    private final TripPeople tripPeople;
    private final TransactionTemplate writeTransaction;
    private final Clock clock;

    TripSharingService(
            TripSharingProperties properties,
            TripSharingRepository repository,
            ChatRepository chatRepository,
            TripAccess tripAccess,
            TripPeople tripPeople,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.properties = properties;
        this.repository = repository;
        this.chatRepository = chatRepository;
        this.tripAccess = tripAccess;
        this.tripPeople = tripPeople;
        this.writeTransaction = LockRetry.readCommitted(transactionManager, false);
        this.clock = clock;
    }

    public TripSharingStatusResponse status() {
        return new TripSharingStatusResponse(
                properties.enabled()
                        ? TripSharingStatusResponse.Status.AVAILABLE
                        : TripSharingStatusResponse.Status.UNAVAILABLE,
                properties.maxMembers(),
                properties.invitationValidDays());
    }

    @Transactional(readOnly = true)
    public TripMemberListResponse listMembers(long userId, long tripId) {
        TripRecord trip = tripAccess.require(userId, tripId, TripPermission.READ);
        Map<Long, String> masks = tripPeople.masks(tripId);
        var items = repository.listMembers(tripId).stream()
                .map(member -> new TripMemberResponse(
                        Long.toString(member.userId()),
                        member.nickname(),
                        TripPeople.maskOf(masks, member.userId(), member.loginId()),
                        member.role(),
                        member.joinedAt(),
                        member.userId() == userId))
                .toList();
        Integer pending = TripAccess.isOwner(trip, userId)
                ? repository.countPendingInvitations(tripId, clock.instant())
                : null;
        return new TripMemberListResponse(items, properties.maxMembers(), pending);
    }

    /** 멤버 본인이 나간다. 만든 사람은 409. 완료한 여행에서도 된다. 교착하면 트랜잭션 전체를 다시 한다. */
    public void leave(long userId, long tripId) {
        LockRetry.run("Leaving a trip", () -> writeTransaction.executeWithoutResult(status -> {
            TripRecord trip = tripAccess.lockOnly(userId, tripId, TripPermission.READ);
            if (TripAccess.isOwner(trip, userId)) {
                throw ApiException.ownerCannotLeave();
            }
            removeLocked(tripId, userId);
        }));
    }

    /** 만든 사람이 멤버를 내보낸다. 멤버가 부르면 403, 자기 자신이면 409, 그런 멤버가 없으면 404. */
    public void removeMember(long userId, long tripId, long memberId) {
        LockRetry.run("Removing a member", () -> writeTransaction.executeWithoutResult(status -> {
            TripRecord trip = tripAccess.lockOnly(userId, tripId, TripPermission.OWNER);
            if (memberId == trip.userId()) {
                throw ApiException.ownerCannotLeave();
            }
            removeLocked(tripId, memberId);
        }));
    }

    /** 여행 행을 잠근 뒤 부른다. 지출, 장소, 확정한 영수증은 남기고 그 여행의 개인 자료만 지운다. */
    private void removeLocked(long tripId, long memberId) {
        if (!repository.deleteMember(tripId, memberId)) {
            throw ApiException.notFound();
        }
        repository.deletePersonalTripRows(tripId, memberId, clock.instant());
        chatRepository.deleteUserTripConversations(memberId, tripId);
    }
}
