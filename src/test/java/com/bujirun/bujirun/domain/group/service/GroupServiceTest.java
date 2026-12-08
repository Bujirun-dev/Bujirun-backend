package com.bujirun.bujirun.domain.group.service;

import com.bujirun.bujirun.domain.auth.repository.UserRepository;
import com.bujirun.bujirun.domain.group.dto.request.CreateGroupRequest;
import com.bujirun.bujirun.domain.group.dto.request.JoinGroupRequest;
import com.bujirun.bujirun.domain.group.dto.response.GroupInvitePreviewResponse;
import com.bujirun.bujirun.domain.group.entity.Group;
import com.bujirun.bujirun.domain.group.repository.GroupMemberRepository;
import com.bujirun.bujirun.domain.group.repository.GroupRepository;
import com.bujirun.bujirun.domain.itinerary.entity.Itinerary;
import com.bujirun.bujirun.domain.itinerary.repository.ItineraryRepository;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class GroupServiceTest {

    private final GroupRepository groupRepository = mock(GroupRepository.class);
    private final GroupMemberRepository groupMemberRepository = mock(GroupMemberRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final ItineraryRepository itineraryRepository = mock(ItineraryRepository.class);
    private final GroupService groupService = new GroupService(
            groupRepository, groupMemberRepository, userRepository, itineraryRepository);

    @Test
    void 완성된_일정의_초대_코드로는_그룹에_참여할_수_없다() {
        UUID groupId = UUID.randomUUID();
        Group group = mock(Group.class);
        when(group.getId()).thenReturn(groupId);
        when(groupRepository.findByInviteCodeForUpdate("DONE1234")).thenReturn(Optional.of(group));
        when(itineraryRepository.findFirstByGroupIdAndStatusOrderByCreatedAtDesc(groupId, "confirmed"))
                .thenReturn(Optional.of(mock(Itinerary.class)));

        assertThatThrownBy(() -> groupService.join(new JoinGroupRequest("DONE1234"), UUID.randomUUID()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("이미 완성되어 참여가 종료된 일정");

        verify(groupMemberRepository, never()).save(any());
    }

    @Test
    void 여행_인원은_1명부터_6명까지_허용한다() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();
            assertThat(validator.validate(new CreateGroupRequest("혼자 부산", 1))).isEmpty();
            assertThat(validator.validate(new CreateGroupRequest("다같이 부산", 6))).isEmpty();
            assertThat(validator.validate(new CreateGroupRequest("부산", 0))).isNotEmpty();
            assertThat(validator.validate(new CreateGroupRequest("부산", 7))).isNotEmpty();
        }
    }

    @Test
    void 혼자_가는_여행을_만들면_정원_1명으로_저장되고_만든_사람이_멤버가_된다() {
        UUID userId = UUID.randomUUID();
        when(groupRepository.findByInviteCode(any())).thenReturn(Optional.empty());
        when(groupRepository.save(any(Group.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(groupService.create(new CreateGroupRequest("혼자 부산", 1), userId).maxMembers()).isEqualTo(1);

        verify(groupMemberRepository).save(argThat(member -> member.getId().getUserId().equals(userId)));
    }

    @Test
    void 방장이_현재_인원으로_시작하면_정원이_줄어_더는_참여할_수_없다() {
        UUID groupId = UUID.randomUUID();
        UUID leaderId = UUID.randomUUID();
        UUID lateUserId = UUID.randomUUID();
        Group group = spy(Group.builder().name("부산").inviteCode("LATE1234").createdBy(leaderId).maxMembers(4).build());
        when(group.getId()).thenReturn(groupId);
        when(groupRepository.findByIdForUpdate(groupId)).thenReturn(Optional.of(group));
        when(groupRepository.findByInviteCodeForUpdate("LATE1234")).thenReturn(Optional.of(group));
        when(groupMemberRepository.existsById_GroupIdAndId_UserId(groupId, leaderId)).thenReturn(true);
        when(groupMemberRepository.countById_GroupId(groupId)).thenReturn(2L);

        assertThat(groupService.startWithCurrentMembers(groupId, leaderId).maxMembers()).isEqualTo(2);
        assertThatThrownBy(() -> groupService.join(new JoinGroupRequest("LATE1234"), lateUserId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("정원이 초과");
    }

    @Test
    void 방장이_아니면_현재_인원으로_시작할_수_없다() {
        UUID groupId = UUID.randomUUID();
        Group group = Group.builder().name("부산").inviteCode("CODE1234").createdBy(UUID.randomUUID()).maxMembers(4).build();
        when(groupRepository.findByIdForUpdate(groupId)).thenReturn(Optional.of(group));

        assertThatThrownBy(() -> groupService.startWithCurrentMembers(groupId, UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("방장만");
        assertThat(group.getMaxMembers()).isEqualTo(4);
    }

    @Test
    void 정원이_찬_그룹에는_새_멤버가_참여할_수_없다() {
        UUID groupId = UUID.randomUUID();
        UUID joiningUserId = UUID.randomUUID();
        Group group = mock(Group.class);
        when(group.getId()).thenReturn(groupId);
        when(group.getMaxMembers()).thenReturn(4);
        when(groupRepository.findByInviteCodeForUpdate("FULL1234")).thenReturn(Optional.of(group));
        when(itineraryRepository.findFirstByGroupIdAndStatusOrderByCreatedAtDesc(groupId, "confirmed"))
                .thenReturn(Optional.empty());
        when(groupMemberRepository.existsById_GroupIdAndId_UserId(groupId, joiningUserId))
                .thenReturn(false);
        when(groupMemberRepository.countById_GroupId(groupId)).thenReturn(4L);

        assertThatThrownBy(() -> groupService.join(new JoinGroupRequest("FULL1234"), joiningUserId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("정원이 초과");

        verify(groupMemberRepository, never()).save(any());
    }

    @Test
    void 정원이_차도_이미_참여한_멤버의_재접속은_허용한다() {
        UUID groupId = UUID.randomUUID();
        UUID existingUserId = UUID.randomUUID();
        Group group = mock(Group.class);
        when(group.getId()).thenReturn(groupId);
        when(groupRepository.findByInviteCodeForUpdate("FULL1234")).thenReturn(Optional.of(group));
        when(itineraryRepository.findFirstByGroupIdAndStatusOrderByCreatedAtDesc(groupId, "confirmed"))
                .thenReturn(Optional.empty());
        when(groupMemberRepository.existsById_GroupIdAndId_UserId(groupId, existingUserId))
                .thenReturn(true);

        groupService.join(new JoinGroupRequest("FULL1234"), existingUserId);

        verify(groupMemberRepository, never()).countById_GroupId(groupId);
        verify(groupMemberRepository, never()).save(any());
    }

    @Test
    void 초대_미리보기에_일정_완료_여부와_일정_id를_내려준다() {
        UUID groupId = UUID.randomUUID();
        UUID itineraryId = UUID.randomUUID();
        Group group = mock(Group.class);
        Itinerary itinerary = mock(Itinerary.class);
        when(group.getId()).thenReturn(groupId);
        when(group.getName()).thenReturn("부산 여행");
        when(groupRepository.findByInviteCode("DONE1234")).thenReturn(Optional.of(group));
        when(groupMemberRepository.countById_GroupId(groupId)).thenReturn(3L);
        when(itineraryRepository.findFirstByGroupIdAndStatusOrderByCreatedAtDesc(groupId, "confirmed"))
                .thenReturn(Optional.of(itinerary));
        when(itinerary.getId()).thenReturn(itineraryId);

        GroupInvitePreviewResponse response = groupService.previewByInviteCode("DONE1234");

        assertThat(response.completed()).isTrue();
        assertThat(response.itineraryId()).isEqualTo(itineraryId);
        assertThat(response.groupName()).isEqualTo("부산 여행");
    }
}
