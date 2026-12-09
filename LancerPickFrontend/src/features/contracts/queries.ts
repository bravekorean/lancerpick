import { useQuery } from '@tanstack/react-query'
import { getContract } from './api'
import { getMemberSession } from '../auth/api'
import { LIVE_REFRESH_MS } from '../../shared/lib/liveRefresh'

export function useContractMember() {
  return useQuery({
    queryKey: ['wallet', 'contract-member'],
    queryFn: ({ signal }) => getMemberSession(signal),
    retry: false,
    gcTime: 0,
    staleTime: 0,
  })
}
export function useContract(id: string, memberId?: string, version?: number) {
  return useQuery({
    queryKey: ['wallet', 'contract', memberId, id, version ?? 'current'],
    queryFn: ({ signal }) => getContract(id, version, signal),
    enabled: !!memberId,
    retry: false,
    gcTime: 0,
    // 상대방의 서명·새 버전 작성도 새로고침 없이 반영되도록 화면을 보는 동안 다시 조회한다.
    refetchInterval: (query) => (query.state.error ? false : LIVE_REFRESH_MS),
    refetchIntervalInBackground: false,
  })
}
