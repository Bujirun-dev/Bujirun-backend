package com.bujirun.bujirun.domain.group.service;

import com.bujirun.bujirun.domain.auth.entity.User;
import com.bujirun.bujirun.domain.auth.repository.UserRepository;
import com.bujirun.bujirun.domain.group.dto.request.CreateGroupRequest;
import com.bujirun.bujirun.domain.group.dto.request.JoinGroupRequest;
import com.bujirun.bujirun.domain.group.dto.response.GroupInvitePreviewResponse;
import com.bujirun.bujirun.domain.group.dto.response.GroupMemberResponse;
import com.bujirun.bujirun.domain.group.dto.response.GroupResponse;
import com.bujirun.bujirun.domain.group.entity.Group;
import com.bujirun.bujirun.domain.group.entity.GroupMember;
import com.bujirun.bujirun.domain.group.repository.GroupMemberRepository;
import com.bujirun.bujirun.domain.group.repository.GroupRepository;
import com.bujirun.bujirun.domain.itinerary.repository.ItineraryRepository;
import com.bujirun.bujirun.domain.itinerary.entity.Itinerary;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class GroupService {

    private static final String INVITE_CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // 혼동되는 0/O/1/I 제외
    private static final int INVITE_CODE_LENGTH = 8;
    private static final int INVITE_CODE_MAX_ATTEMPTS = 5;
    private static final int DEFAULT_MAX_MEMBERS = 6;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final GroupRepository groupRepository;
    private final GroupMemberRepository groupMemberRepository;
    private final UserRepository userRepository;
    private final ItineraryRepository itineraryRepository;

    @Transactional
    public GroupResponse create(CreateGroupRequest req, UUID userId) {
        String normalizedName = req.name() == null ? "" : req.name().trim();
        if (normalizedName.isEmpty()) {
            throw new IllegalArgumentException("여행명을 입력해주세요.");
        }

        boolean duplicateName = groupMemberRepository.findById_UserId(userId).stream()
                .map(member -> groupRepository.findById(member.getId().getGroupId()).orElse(null))
                .filter(group -> group != null && group.getName() != null)
                .anyMatch(group -> group.getName().trim().toLowerCase(Locale.ROOT)
                        .equals(normalizedName.toLowerCase(Locale.ROOT)));
        if (duplicateName) {
            throw new IllegalStateException("이미 사용 중인 여행명이에요.");
        }

        Group group = groupRepository.save(Group.builder()
                .name(normalizedName)
                .inviteCode(generateUniqueInviteCode())
                .createdBy(userId)
                .maxMembers(req.maxMembers() != null ? req.maxMembers() : DEFAULT_MAX_MEMBERS)
                .build());

        groupMemberRepository.save(GroupMember.builder()
                .groupId(group.getId())
                .userId(userId)
                .build());

        return GroupResponse.from(group);
    }

    @Transactional
    public GroupResponse join(JoinGroupRequest req, UUID userId) {
        // 그룹 행을 잠근 상태에서 정원 확인과 멤버 추가를 수행해 동시 참여 요청도
        // 설정된 정원을 넘어 저장되지 않도록 직렬화한다.
        Group group = groupRepository.findByInviteCodeForUpdate(req.inviteCode())
                .orElseThrow(() -> new EntityNotFoundException("초대 코드를 찾을 수 없습니다."));

        if (findCompletedItinerary(group.getId()) != null) {
            throw new IllegalStateException("이미 완성되어 참여가 종료된 일정입니다.");
        }

        if (!groupMemberRepository.existsById_GroupIdAndId_UserId(group.getId(), userId)) {
            long memberCount = groupMemberRepository.countById_GroupId(group.getId());
            if (memberCount >= group.getMaxMembers()) {
                throw new IllegalStateException("그룹 정원이 초과되어 참여할 수 없습니다.");
            }
            groupMemberRepository.save(GroupMember.builder()
                    .groupId(group.getId())
                    .userId(userId)
                    .build());
        }

        return GroupResponse.from(group);
    }

    // 방장이 남은 친구를 기다리지 않고 지금 모인 인원으로 시작한다. 정원을 현재 인원으로 줄여서
    // 먼저 들어온 멤버의 초대 화면도 "전원 모임"이 되고, 이후 참여는 정원 초과로 막힌다.
    @Transactional
    public GroupResponse startWithCurrentMembers(UUID groupId, UUID userId) {
        // join()과 같은 행을 잠가, 인원을 세는 사이에 새 멤버가 들어오지 못하게 한다.
        Group group = groupRepository.findByIdForUpdate(groupId)
                .orElseThrow(() -> new EntityNotFoundException("그룹을 찾을 수 없습니다."));
        if (!group.getCreatedBy().equals(userId)) {
            throw new IllegalArgumentException("방장만 일정을 시작할 수 있습니다.");
        }
        validateMember(groupId, userId);

        group.closeRecruitment((int) groupMemberRepository.countById_GroupId(groupId));
        return GroupResponse.from(group);
    }

    public GroupInvitePreviewResponse previewByInviteCode(String inviteCode) {
        Group group = groupRepository.findByInviteCode(inviteCode)
                .orElseThrow(() -> new EntityNotFoundException("초대 코드를 찾을 수 없습니다."));

        String inviterNickname = userRepository.findById(group.getCreatedBy())
                .map(User::getNickname)
                .orElse(null);

        long memberCount = groupMemberRepository.countById_GroupId(group.getId());
        Itinerary completedItinerary = findCompletedItinerary(group.getId());

        return new GroupInvitePreviewResponse(
                group.getName(),
                inviterNickname,
                memberCount,
                group.getMaxMembers(),
                completedItinerary != null,
                completedItinerary != null ? completedItinerary.getId() : null
        );
    }

    public List<GroupResponse> getMyGroups(UUID userId) {
        return groupMemberRepository.findById_UserId(userId).stream()
                .map(gm -> groupRepository.findById(gm.getId().getGroupId()).orElseThrow())
                .map(GroupResponse::from)
                .toList();
    }

    public List<GroupMemberResponse> getMembers(UUID groupId, UUID userId) {
        validateMember(groupId, userId);

        UUID leaderId = groupRepository.findById(groupId)
                .map(Group::getCreatedBy)
                .orElse(null);

        return groupMemberRepository.findById_GroupId(groupId).stream()
                .map(gm -> {
                    UUID memberId = gm.getId().getUserId();
                    User member = userRepository.findById(memberId).orElse(null);
                    String nickname = member != null ? member.getNickname() : null;
                    String profileImageUrl = member != null ? member.getProfileImageUrl() : null;
                    return new GroupMemberResponse(
                            memberId, nickname, profileImageUrl, gm.getJoinedAt(), memberId.equals(leaderId));
                })
                .toList();
    }

    public void validateMember(UUID groupId, UUID userId) {
        if (!groupMemberRepository.existsById_GroupIdAndId_UserId(groupId, userId)) {
            throw new IllegalArgumentException("그룹 멤버만 접근할 수 있습니다.");
        }
    }

    // 그룹에서 나가기. 남은 멤버가 없어지면(마지막 1인이 나가는 경우) 그룹의 일정과 그룹 자체를 함께 삭제한다.
    @Transactional
    public void leave(UUID groupId, UUID userId) {
        validateMember(groupId, userId);

        long memberCount = groupMemberRepository.countById_GroupId(groupId);
        if (memberCount <= 1) {
            itineraryRepository.deleteAll(itineraryRepository.findByGroupId(groupId));
            groupRepository.deleteById(groupId); // group_members는 ON DELETE CASCADE로 함께 삭제됨
        } else {
            groupMemberRepository.deleteById_GroupIdAndId_UserId(groupId, userId);
        }
    }

    private String generateUniqueInviteCode() {
        for (int attempt = 0; attempt < INVITE_CODE_MAX_ATTEMPTS; attempt++) {
            String code = generateInviteCode();
            if (groupRepository.findByInviteCode(code).isEmpty()) {
                return code;
            }
        }
        throw new IllegalStateException("초대 코드 생성에 실패했습니다. 다시 시도해주세요.");
    }

    private Itinerary findCompletedItinerary(UUID groupId) {
        return itineraryRepository
                .findFirstByGroupIdAndStatusOrderByCreatedAtDesc(groupId, "confirmed")
                .orElse(null);
    }

    private String generateInviteCode() {
        StringBuilder sb = new StringBuilder(INVITE_CODE_LENGTH);
        for (int i = 0; i < INVITE_CODE_LENGTH; i++) {
            sb.append(INVITE_CODE_CHARS.charAt(RANDOM.nextInt(INVITE_CODE_CHARS.length())));
        }
        return sb.toString();
    }
}
