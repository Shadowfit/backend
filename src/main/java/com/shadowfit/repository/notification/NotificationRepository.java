package com.shadowfit.repository.notification;

import com.shadowfit.model.notification.Notification;
import com.shadowfit.model.notification.NotificationType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Optional;

@Repository
public interface NotificationRepository extends JpaRepository<Notification, Long> {

    // 재촉 전 «오늘 이미 보냈나» — UNIQUE 와 같은 네 열. 이 확인과 INSERT 사이의 더블탭은 제약이 막는다.
    boolean existsBySenderIdAndRecipientIdAndTypeAndTargetDate(Long senderId, Long recipientId,
                                                               NotificationType type, LocalDate targetDate);

    // 알림함 — 수신자의 것을 최신순으로. sender 는 닉네임·프로필을 실어야 해서 같이 읽는다(N+1 방지).
    @EntityGraph(attributePaths = "sender")
    Page<Notification> findAllByRecipientIdOrderByCreatedAtDescIdDesc(Long recipientId, Pageable pageable);

    // 읽음 처리 — «내 것» 만. 남의 id 는 존재하지 않는 것과 같게(404) 다룬다.
    Optional<Notification> findByIdAndRecipientId(Long id, Long recipientId);

    // 종 아이콘 배지 — 안 읽은 알림 수. 인덱스 (recipient_id, created_at) 의 선두 열로 좁힌다.
    long countByRecipientIdAndReadAtIsNull(Long recipientId);

    /** 알림함 + 차단 관계인 사람이 보낸 것 제외(문서 40 R3). 보낸 사람이 없는(탈퇴) 알림은 남는다. {@code hidden} 은 비면 안 된다. */
    @EntityGraph(attributePaths = "sender")
    @org.springframework.data.jpa.repository.Query(value = """
            select n from Notification n
             where n.recipient.id = :recipientId
               and (n.sender is null or n.sender.id not in :hidden)
             order by n.createdAt desc, n.id desc""",
            countQuery = """
            select count(n) from Notification n
             where n.recipient.id = :recipientId
               and (n.sender is null or n.sender.id not in :hidden)""")
    Page<Notification> findVisibleByRecipientId(
            @org.springframework.data.repository.query.Param("recipientId") Long recipientId,
            @org.springframework.data.repository.query.Param("hidden") java.util.Collection<Long> hidden,
            Pageable pageable);

    @org.springframework.data.jpa.repository.Query("""
            select count(n) from Notification n
             where n.recipient.id = :recipientId and n.readAt is null
               and (n.sender is null or n.sender.id not in :hidden)""")
    long countVisibleUnread(@org.springframework.data.repository.query.Param("recipientId") Long recipientId,
                            @org.springframework.data.repository.query.Param("hidden") java.util.Collection<Long> hidden);

    // 오늘 내가 이미 재촉한 사람들 — 화면을 다시 열어도 «재촉함» 이 유지되게. UNIQUE 의 선두 두 열(sender, recipient)로 읽는다.
    @org.springframework.data.jpa.repository.Query("select n.recipient.id from Notification n "
            + "where n.sender.id = :senderId and n.type = :type and n.targetDate = :targetDate")
    java.util.List<Long> findRecipientIdsBySenderIdAndTypeAndTargetDate(
            @org.springframework.data.repository.query.Param("senderId") Long senderId,
            @org.springframework.data.repository.query.Param("type") NotificationType type,
            @org.springframework.data.repository.query.Param("targetDate") LocalDate targetDate);
}
