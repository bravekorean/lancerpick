package com.example.lancerpick.auth.service;

import com.example.lancerpick.common.security.AuthVersionLookup;
import com.example.lancerpick.member.repository.MemberRepository;
import com.example.lancerpick.member.service.MemberSanctionQuery;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** HTTP·소켓 인증 재검사에서 보안 잠금 여부와 현재 인증 버전을 잠금 없이 조회한다. */
@Service
@RequiredArgsConstructor
public class MemberAuthVersionLookup implements AuthVersionLookup {

    private final MemberRepository memberRepository;
    private final MemberSanctionQuery sanctions;

    @Override
    public Optional<Long> currentAuthVersion(long memberId) {
        if (sanctions.restriction(memberId).securityLocked()) {
            return Optional.empty();
        }
        return memberRepository.findAuthVersionById(memberId);
    }
}
