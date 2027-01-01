package com.shadowfit.model.member;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

// 바뀐 필드만 UPDATE 한다 — 기본값(모든 컬럼)이면 온보딩과 음성 설정을 동시에 저장할 때 한쪽이 옛 값으로 되돌아간다.
// 두 저장이 고치는 필드가 겹치지 않고 서로 지켜야 할 규칙도 없어 행 잠금까지는 쓰지 않는다.
@DynamicUpdate
@Entity
@Getter
@Builder
@NoArgsConstructor(access= AccessLevel.PROTECTED)
@AllArgsConstructor
@Table(name="users")
public class Member {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "username", nullable = false, unique = true, length = 50)
    private String username;

    @Column(nullable = false, unique = true, length = 100)
    private String email;

    /** null = 소셜로만 가입해 비밀번호가 없다(V64). 가입할 때만 이 필드로 저장한다. 바꾸는 길은 {@code MemberRepository.updatePassword} 하나 — 이유는 {@link #suspendedUntil} 과 같다. */
    @Column(length = 255, updatable = false)
    private String password;

    @Column(name = "profile_image_url", length = 500)
    private String profileImageUrl;

    @Column(name = "preferred_url", length = 500)
    private String preferredUrl;

    @Enumerated(EnumType.STRING)
    @Column(name="selected_persona",nullable=false, length = 10)
    @Builder.Default
    private SelectedPersona selectedPersona = SelectedPersona.BEGINNER;

    @Enumerated(EnumType.STRING)
    @Column(nullable=false)
    @Builder.Default
    private UserRole role = UserRole.USER;

    @Enumerated(EnumType.STRING)
    @Column(length = 10)
    private Sex sex;

    @CreationTimestamp
    @Column(name="created_at",updatable=false, nullable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name="updated_at")
    private LocalDateTime updatedAt;

    // --- 온보딩 관련 데이터 추가 ---

    @Column(columnDefinition = "DECIMAL(5,1)")
    private Double height;

    @Column(columnDefinition = "DECIMAL(5,1)")
    private Double weight;

    /** 키·몸무게의 암호문(V70, docs/decisions/pii-column-encryption.md). 1단계: 쓰기만 하고 읽기는 위의 평문 열이다. */
    @Column(name = "height_enc", length = 100)
    private String heightCiphertext;

    @Column(name = "weight_enc", length = 100)
    private String weightCiphertext;

    @Enumerated(EnumType.STRING)
    @Column(name = "workout_level")
    private WorkoutLevel workoutLevel;

    /** 운동 수준을 마지막으로 바꾸거나 지운 시각(V65). 추천은 이보다 먼저 시작한 세션의 난이도를 잇지 않는다. null = 바꾼 적 없음. */
    @Column(name = "workout_level_changed_at")
    private LocalDateTime workoutLevelChangedAt;

    @Column(name = "onboarding_completed", nullable = false)
    @Builder.Default
    private boolean onboardingCompleted = false; // 온보딩 완료 여부

    // --- TTS 음성 피드백 사용자 설정 ---

    @Column(name = "tts_enabled", nullable = false)
    @Builder.Default
    private Boolean ttsEnabled = true;

    @Column(name = "tts_speed", nullable = false, precision = 3, scale = 1)
    @Builder.Default
    private BigDecimal ttsSpeed = new BigDecimal("1.0");

    /** 영구 정지를 나타내는 해제 시각(V46). */
    public static final LocalDateTime SUSPENDED_FOREVER = LocalDateTime.of(9999, 12, 31, 0, 0);

    /**
     * 정지가 풀리는 시각(V46, 문서 40 R4). null = 정지된 적 없음, 과거 = 만료, {@link #SUSPENDED_FOREVER} = 영구.
     *
     * <p>{@code updatable = false} 인 이유: 이 엔티티는 저장할 때 모든 열을 쓴다. 정지 직전에 읽어 둔 회원을 온보딩 요청이 뒤늦게
     * 저장하면 옛 값(null)이 정지를 지운다. 그래서 바꾸는 길을 {@code MemberRepository.updateSuspendedUntil} 하나로 둔다.
     */
    @Column(name = "suspended_until", updatable = false)
    private LocalDateTime suspendedUntil;

    /** 비밀번호를 마지막으로 바꾼 시각(V47). 이보다 먼저 발급된 토큰은 받지 않는다({@code JwtUtil.isIssuedBefore}). null = 바꾼 적 없음. */
    @Column(name = "credentials_changed_at", updatable = false)
    private LocalDateTime credentialsChangedAt;

    /** 지금 정지 중인가 — 만료는 시각 비교로 판정하므로 푸는 스케줄러가 없다. */
    public boolean isSuspendedAt(LocalDateTime now) {
        return suspendedUntil != null && suspendedUntil.isAfter(now);
    }

    /** 건강정보 동의를 거뒀다(#1512). 온보딩을 마쳤다는 표시는 남긴다 — 지우면 앱이 온보딩으로 되돌려 보낸다. */
    public void clearHealthInfo(LocalDateTime at) {
        this.height = null;
        this.weight = null;
        storeHealthCiphertext(null, null);
        if (workoutLevel != null) changeWorkoutLevel(null, at);
    }

    /** 평문 키·몸무게를 바꾸면 같은 트랜잭션에서 이것도 부른다({@code HealthDataCipher}). */
    public void storeHealthCiphertext(String height, String weight) {
        this.heightCiphertext = height;
        this.weightCiphertext = weight;
    }

    public void completeOnboarding(){
        this.onboardingCompleted = true;
    }

    /** null 인 값은 바꾸지 않는다(부분 저장). */
    public void updateTtsPreferences(Boolean ttsEnabled, BigDecimal ttsSpeed) {
        if (ttsEnabled != null) this.ttsEnabled = ttsEnabled;
        if (ttsSpeed != null) this.ttsSpeed = ttsSpeed;
    }

    /** null 인 값은 바꾸지 않는다(온보딩은 단계별로 나눠 저장한다). */
    public void updateOnboarding(SelectedPersona selectedPersona, WorkoutLevel workoutLevel,
                                 Double height, Double weight, String preferredUrl, LocalDateTime now) {
        if (selectedPersona != null) this.selectedPersona = selectedPersona;
        // 앱의 «정보 수정» 은 안 바꾼 값도 함께 보낸다 — 달라졌을 때만 «바꿨다» 로 본다
        if (workoutLevel != null && workoutLevel != this.workoutLevel) changeWorkoutLevel(workoutLevel, now);
        if (height != null) this.height = height;
        if (weight != null) this.weight = weight;
        if (preferredUrl != null) this.preferredUrl = preferredUrl;
    }

    /** 세션 시작 시각과 비교하므로 같은 초 단위로 자른다(DATETIME 은 반올림한다). */
    private void changeWorkoutLevel(WorkoutLevel level, LocalDateTime at) {
        this.workoutLevel = level;
        this.workoutLevelChangedAt = at.withNano(0);
    }

}
