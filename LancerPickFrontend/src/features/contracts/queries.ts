import { useQuery } from '@tanstack/react-query'
import { getContract } from './api'
import { ApiError } from '../../shared/api/client'
import { getMemberSession } from '../auth/api'
import { useLiveRefreshInterval } from '../live-updates/context'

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
  const interval = useLiveRefreshInterval()
  return useQuery({
    queryKey: ['wallet', 'contract', memberId, id, version ?? 'current'],
    queryFn: ({ signal }) => getContract(id, version, signal),
    enabled: !!memberId,
    retry: false,
    gcTime: 0,
    // 상대방의 서명·새 버전 작성도 새로고침 없이 반영되도록 화면을 보는 동안 다시 조회한다.
    // 계약 미작성 404와 일시 오류는 계속 조회하고, 로그인·권한 실패에서만 멈춘다.
    refetchInterval: (query) => contractRefetchInterval(query.state.error, interval),
    refetchIntervalInBackground: false,
  })
}

/** 계약 미작성 404·일시 오류는 계속 조회하고, 로그인·권한 실패(401·403)에서만 멈춘다. */
export function contractRefetchInterval(error: unknown, interval: number): number | false {
  return error instanceof ApiError && (error.status === 401 || error.status === 403) ? false : interval
}
