package com.shadowfit.integration;

import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.MemberErasure;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.member.MemberErasureRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.member.ErasureReplayService;
import com.shadowfit.service.member.MemberService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 파기 기록(V44)이 백업 복원 뒤에도 탈퇴를 지켜 내는가 — {@code docs/decisions/erasure-survives-restore.md}.
 *
 * <p>«복원» 은 회원 행이 다시 생기고 파기 기록이 다시 부어진 상태로 흉내 낸다(실제 덤프 복원은 문서 §4 의 훈련으로 확인).
 */
@SpringBootTest
@Transactional
@DisplayName("파기 기록 — 복원으로 되살아난 탈퇴 회원 재삭제")
class ErasureReplayIntegrationTest {

    @Autowired private MemberService memberService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private MemberErasureRepository erasureRepository;
    @Autowired private ErasureReplayService replayService;
    @Autowired private EntityManager em;

    private Member saveMember(String email) {
        return memberRepository.saveAndFlush(Member.builder()
                .email(email).username(email.substring(0, 6)).password("dummy")
                .selectedPersona(SelectedPersona.BEGINNER).role(UserRole.USER).build());
    }

    private Object dbCreatedAt(Long id) {
        return em.createNativeQuery("SELECT created_at FROM users WHERE id = ?1").setParameter(1, id).getSingleResult();
    }

    @Test
    @DisplayName("탈퇴하면 같은 커밋으로 파기 기록이 남는다 — id 와 DB 의 가입 시각 그대로, 이메일 없이")
    void withdrawalLeavesRecord() {
        Member m = saveMember("erase1@test.com");
        Object createdAt = dbCreatedAt(m.getId());

        memberService.deleteAccount("erase1@test.com");
        em.flush();
        em.clear();

        MemberErasure rec = erasureRepository.findById(m.getId()).orElseThrow();
        assertThat(Timestamp.valueOf(rec.getMemberCreatedAt())).isEqualTo(createdAt);
        assertThat(rec.getErasedAt()).isNotNull();
        assertThat(memberRepository.findById(m.getId())).isEmpty();
    }

    @Test
    @DisplayName("파기 기록이 있는데 회원이 있으면(복원) 다시 지운다")
    void resurrectedMemberIsErasedAgain() {
        Member m = saveMember("erase2@test.com");
        erasureRepository.record(m.getId(), LocalDateTime.now());   // 복원 뒤: 덤프의 회원 행 + 다시 부은 파기 기록

        assertThat(replayService.replay()).isEqualTo(1);
        em.flush();
        em.clear();

        assertThat(memberRepository.findById(m.getId())).isEmpty();
        assertThat(erasureRepository.findById(m.getId())).as("다시 지운 뒤에도 기록은 남는다").isPresent();
    }

    @Test
    @DisplayName("같은 id 라도 가입 시각이 다르면 다른 사람이다 — 지우지 않는다")
    void sameIdDifferentSignupIsKept() {
        Member m = saveMember("erase3@test.com");
        em.createNativeQuery("INSERT INTO member_erasures (member_id, member_created_at, erased_at) VALUES (?1, ?2, ?3)")
                .setParameter(1, m.getId())
                .setParameter(2, Timestamp.valueOf(LocalDateTime.of(2020, 1, 1, 0, 0)))
                .setParameter(3, Timestamp.valueOf(LocalDateTime.now()))
                .executeUpdate();

        assertThat(replayService.replay()).isZero();
        assertThat(erasureRepository.countIdReusedByOthers()).isEqualTo(1);
        assertThat(memberRepository.findById(m.getId())).isPresent();
    }

    @Test
    @DisplayName("평소(되살아난 사람 없음)에는 아무것도 지우지 않는다")
    void nothingToReplay() {
        saveMember("erase4@test.com");
        assertThat(replayService.replay()).isZero();
    }

    @Test
    @DisplayName("보관 기간(40일)이 지난 기록만 지운다")
    void purgesOnlyOldRecords() {
        for (long id : new long[]{900_001L, 900_002L}) {
            em.createNativeQuery("INSERT INTO member_erasures (member_id, member_created_at, erased_at) VALUES (?1, NULL, ?2)")
                    .setParameter(1, id)
                    .setParameter(2, Timestamp.valueOf(LocalDateTime.now().minusDays(id == 900_001L ? 41 : 39)))
                    .executeUpdate();
        }
        assertThat(replayService.purgeOldRecords()).isEqualTo(1);
        assertThat(erasureRepository.findById(900_001L)).isEmpty();
        assertThat(erasureRepository.findById(900_002L)).isPresent();
    }
}
