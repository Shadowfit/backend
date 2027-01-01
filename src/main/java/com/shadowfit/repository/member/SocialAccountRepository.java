package com.shadowfit.repository.member;

import com.shadowfit.model.member.SocialAccount;
import com.shadowfit.model.member.SocialProvider;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SocialAccountRepository extends JpaRepository<SocialAccount, Long> {
    Optional<SocialAccount> findByProviderAndProviderUserId(SocialProvider provider, String providerUserId);

    List<SocialAccount> findAllByMemberId(Long memberId);
}
