package com.shadowfit.service.member;

import com.shadowfit.global.security.crypto.HealthDataCipher;
import java.util.Base64;
import com.shadowfit.dto.onboarding.OnboardingDto;
import com.shadowfit.dto.onboarding.OnboardingRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.model.member.WorkoutLevel;
import com.shadowfit.repository.member.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@DisplayName("OnboardingService 테스트")
class OnboardingServiceTest {

    @Mock private MemberRepository memberRepository;
    @Mock private ConsentService consentService;
    private OnboardingService service;

    private static final String EMAIL = "test@test.com";

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new OnboardingService(memberRepository, consentService, Clock.fixed(Instant.parse("2026-12-30T00:00:00Z"), ZoneId.of("Asia/Seoul")),
                new HealthDataCipher(Base64.getEncoder().encodeToString(new byte[32])));
    }

    private Member freshMember() {
        return Member.builder().id(1L).email(EMAIL).username("u").password("p").role(UserRole.USER).build();
    }

    @Test
    @DisplayName("필수 4개 필드(페르소나·레벨·키·몸무게)가 채워지면 onboardingCompleted가 true — 선호 영상은 조건이 아니다(#802)")
    void updateOnboarding_allFieldsPresent_completesOnboarding() {
        Member member = freshMember();
        when(memberRepository.findByEmail(EMAIL)).thenReturn(Optional.of(member));
        OnboardingRequestDto dto = OnboardingRequestDto.builder()
                .selectedPersona(SelectedPersona.ADVANCED)
                .workoutLevel(WorkoutLevel.BEGINNER)
                .height(180.0).weight(75.0)
                .build(); // preferredUrl 없음

        OnboardingDto result = service.updateOnboarding(EMAIL, dto);

        assertThat(member.isOnboardingCompleted()).isTrue();
        assertThat(result.getHeight()).isEqualTo(180.0);
    }

    @Test
    @DisplayName("운동 수준이 정말 달라졌을 때만 바꾼 시각을 남긴다 — 정보 수정은 안 바꾼 값도 함께 보낸다")
    void updateOnboarding_recordsLevelChangeOnlyWhenDifferent() {
        Member member = freshMember();
        LocalDateTime before = LocalDateTime.of(2026, 1, 1, 0, 0);
        member.updateOnboarding(null, WorkoutLevel.BEGINNER, null, null, null, before);
        when(memberRepository.findByEmail(EMAIL)).thenReturn(Optional.of(member));

        service.updateOnboarding(EMAIL, OnboardingRequestDto.builder().workoutLevel(WorkoutLevel.BEGINNER).weight(70.0).build());
        assertThat(member.getWorkoutLevelChangedAt()).isEqualTo(before);

        service.updateOnboarding(EMAIL, OnboardingRequestDto.builder().workoutLevel(WorkoutLevel.EXPERT).build());
        assertThat(member.getWorkoutLevelChangedAt()).isEqualTo(LocalDateTime.of(2026, 12, 30, 9, 0));

        LocalDateTime withdrawn = LocalDateTime.of(2026, 12, 31, 0, 0);
        member.clearHealthInfo(withdrawn);
        member.clearHealthInfo(withdrawn.plusDays(1)); // 두 번째는 지울 것이 없다
        assertThat(member.getWorkoutLevelChangedAt()).isEqualTo(withdrawn);
    }

    @Test
    @DisplayName("옛 앱이 preferredUrl 을 같이 보내도 그대로 받아 저장하고 완료된다(하위 호환)")
    void updateOnboarding_oldClientStillSendingPreferredUrl_isAccepted() {
        Member member = freshMember();
        when(memberRepository.findByEmail(EMAIL)).thenReturn(Optional.of(member));
        OnboardingRequestDto dto = OnboardingRequestDto.builder()
                .selectedPersona(SelectedPersona.ADVANCED)
                .workoutLevel(WorkoutLevel.BEGINNER)
                .height(180.0).weight(75.0)
                .preferredUrl("https://youtu.be/dummy")
                .build();

        OnboardingDto result = service.updateOnboarding(EMAIL, dto);

        assertThat(member.isOnboardingCompleted()).isTrue();
        assertThat(result.getPreferredUrl()).isEqualTo("https://youtu.be/dummy");
    }

    @Test
    @DisplayName("일부 필드만 채워지면 onboardingCompleted는 그대로 false (부분 저장)")
    void updateOnboarding_partialFields_doesNotComplete() {
        Member member = freshMember();
        when(memberRepository.findByEmail(EMAIL)).thenReturn(Optional.of(member));
        OnboardingRequestDto dto = OnboardingRequestDto.builder()
                .selectedPersona(SelectedPersona.ADVANCED)
                .build(); // 나머지 4개는 null

        service.updateOnboarding(EMAIL, dto);

        assertThat(member.isOnboardingCompleted()).isFalse();
        assertThat(member.getSelectedPersona()).isEqualTo(SelectedPersona.ADVANCED);
    }

    @Test
    @DisplayName("존재하지 않는 이메일이면 USER_NOT_FOUND")
    void updateOnboarding_userNotFound_throws() {
        when(memberRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateOnboarding(EMAIL, new OnboardingRequestDto()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.USER_NOT_FOUND);
    }

    @Test
    @DisplayName("readOnboarding — 존재하면 현재 값 그대로 반환")
    void readOnboarding_success() {
        Member member = freshMember();
        member.updateOnboarding(null, null, 170.0, null, null, LocalDateTime.now());
        when(memberRepository.findByEmail(EMAIL)).thenReturn(Optional.of(member));

        OnboardingDto result = service.readOnboarding(EMAIL);

        assertThat(result.getHeight()).isEqualTo(170.0);
    }

    @Test
    @DisplayName("readOnboarding — 존재하지 않으면 USER_NOT_FOUND")
    void readOnboarding_userNotFound_throws() {
        when(memberRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.readOnboarding(EMAIL))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.USER_NOT_FOUND);
    }
}
