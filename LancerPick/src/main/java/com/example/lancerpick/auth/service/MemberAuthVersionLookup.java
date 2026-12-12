package com.example.lancerpick.auth.service;

import com.example.lancerpick.common.security.AuthVersionLookup;
import com.example.lancerpick.common.time.UtcTimes;
import com.example.lancerpick.member.repository.MemberRepository;
import com.example.lancerpick.member.service.MemberSanctionQuery;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** HTTP·소켓 인증 재검사에서 보안 잠금 여부와 현재 인증 버전을 잠금 없이 조회한다. */
@Service
@RequiredArgsConstructor
public class MemberAuthVersionLookup implements AuthVersionLookup {

    private final MemberRepository memberRepository;
    private final MemberSanctionQuery sanctions;
    private final Clock clock;

    @Override
    public Map<Long, Long> currentAuthVersions(Set<Long> memberIds) {
        if (memberIds.isEmpty()) return Map.of();
        return memberRepository.findUnlockedAuthVersions(memberIds, UtcTimes.nowMicros(clock)).stream()
                .collect(Collectors.toMap(
                        MemberRepository.AuthVersion::getMemberId, MemberRepository.AuthVersion::getVersion));
    }

    @Override
    public Optional<Long> currentAuthVersion(long memberId) {
        if (sanctions.restriction(memberId).securityLocked()) {
            return Optional.empty();
        }
        return memberRepository.findAuthVersionById(memberId);
    }
}
