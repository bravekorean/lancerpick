import { getMemberSession } from '../auth/api'
import { getOrder, getOrders, getOrderFunds, getReviewTimer } from './api'
import { reviewTimerRefetchInterval } from './reviewTimer'
import type { OrderListFilters } from './listFilters'
import { useQuery } from '@tanstack/react-query'
import { useLiveRefreshInterval } from '../live-updates/context'

function orderListKey(filters: OrderListFilters) {
  const { side, status, page, q, from, to, sort } = filters
  return ['wallet', 'orders', side, status, page, q, from, to, sort] as const
}

export function useOrders(filters: OrderListFilters) {
  const interval = useLiveRefreshInterval()
  return useQuery({
    queryKey: orderListKey(filters),
    queryFn: ({ signal }) => getOrders(filters, signal),
    retry: false,
    gcTime: 0,
    refetchInterval: interval,
    refetchIntervalInBackground: false,
  })
}

/** live가 false면(예: 최소화된 채팅 도크) 주기 조회를 하지 않는다. */
export function useOrder(id: string, live = true) {
  const interval = useLiveRefreshInterval()
  return useQuery({
    queryKey: ['wallet', 'order', id],
    queryFn: ({ signal }) => getOrder(id, signal),
    retry: false,
    gcTime: 0,
    // 상대방의 수락·계약 서명·납품 등이 새로고침 없이 반영되도록 화면을 보는 동안 다시 조회한다.
    refetchInterval: orderRefetchInterval(live, interval),
    refetchIntervalInBackground: false,
  })
}

export function useOrderEntryMember() {
  return useQuery({
    queryKey: ['order-entry-session'],
    queryFn: ({ signal }) => getMemberSession(signal),
    retry: false,
    gcTime: 0,
    staleTime: 0,
  })
}

export function useOrderFunds(id: string) {
  const interval = useLiveRefreshInterval()
  return useQuery({
    queryKey: ['wallet', 'order-funds', id],
    queryFn: ({ signal }) => getOrderFunds(id, signal),
    retry: false,
    gcTime: 0,
    // 상대방의 수락·계약 서명·납품 등이 새로고침 없이 반영되도록 화면을 보는 동안 다시 조회한다.
    refetchInterval: interval,
    refetchIntervalInBackground: false,
  })
}

// 주문 변경 후 ['wallet'] 무효화로 함께 다시 조회되도록 wallet 하위 키를 쓴다.
export function useReviewTimer(id: string) {
  return useQuery({
    queryKey: ['wallet', 'order-review-timer', id],
    queryFn: ({ signal }) => getReviewTimer(id, signal),
    retry: false,
    gcTime: 0,
    refetchInterval: (query) => reviewTimerRefetchInterval(query.state.data, !!query.state.error),
    refetchIntervalInBackground: false,
  })
}

/** 주문 상세 주기 조회 간격. 최소화된 채팅 도크처럼 보이지 않는 곳에서는 끈다. */
export function orderRefetchInterval(live: boolean, interval: number): number | false {
  return live ? interval : false
}
