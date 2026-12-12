import { skipToken, useInfiniteQuery, useQuery, type QueryClient } from '@tanstack/react-query'
import { getMemberSession } from '../auth/api'
import { useLiveRefreshInterval } from '../live-updates/context'
import { getChatMessages, getChatThreads, getChatUnreadCount } from './api'
import { pendingChatKey, type PendingChatSend } from './pending'

/** Data-only account cache. Invalidations must never resend a command or discard its UUID. */
export function usePendingChatSend(memberId: string, orderId: string) {
  return (
    useQuery<PendingChatSend | null>({
      queryKey: pendingChatKey(memberId, orderId),
      queryFn: skipToken,
      initialData: null,
      gcTime: Infinity,
      staleTime: Infinity,
    }).data ?? null
  )
}

// 로그인/계정 전환 시 공통 accountCache가 auth 외 조회를 취소·제거한다.
export const chatKeys = {
  threads: ['order-chat', 'threads'] as const,
  unread: ['order-chat', 'unread'] as const,
  member: ['order-chat', 'member'] as const,
  messages: (orderId: string, memberId: string) => ['order-chat', 'messages', orderId, memberId] as const,
}

export function useChatThreads(memberId: string, q: string, page: number, enabled: boolean) {
  const interval = useLiveRefreshInterval()
  return useQuery({
    queryKey: [...chatKeys.threads, memberId, q, page],
    queryFn: ({ signal }) => getChatThreads(q, page, signal),
    enabled,
    retry: false,
    gcTime: 0,
    staleTime: 0,
    refetchInterval: enabled ? interval : false,
    refetchIntervalInBackground: false,
  })
}

export function useChatMember() {
  return useQuery({
    queryKey: chatKeys.member,
    queryFn: ({ signal }) => getMemberSession(signal),
    retry: false,
    gcTime: 0,
    staleTime: 0,
    refetchOnMount: 'always',
  })
}

export function useChatMessages(orderId: string, memberId: string) {
  return useInfiniteQuery({
    queryKey: chatKeys.messages(orderId, memberId),
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam, signal }) => getChatMessages(orderId, { beforeSequence: pageParam }, signal),
    getNextPageParam: (page) => (page.hasMore ? (page.nextCursor ?? undefined) : undefined),
    retry: false,
    gcTime: 0,
  })
}

/**
 * 헤더 배지용 안 읽은 대화방 수. 숫자 하나만 받는 가벼운 조회이며 백그라운드 탭에서는 조회하지 않는다.
 * 새 메시지·다른 기기의 읽음은 회원별 실시간 갱신(`chats`)으로 다시 조회하고, 주기 조회는 누락 확인용이다.
 */
export function useChatUnreadCount(memberId: string, enabled: boolean) {
  const interval = useLiveRefreshInterval()
  return useQuery({
    queryKey: [...chatKeys.unread, memberId],
    queryFn: ({ signal }) => getChatUnreadCount(signal),
    enabled,
    retry: false,
    refetchInterval: enabled ? interval : false,
    refetchIntervalInBackground: false,
  })
}

/**
 * 안 읽음 표시(헤더 배지·대화 목록)를 서버 값으로 다시 맞춘다. 이 탭의 읽음 처리 성공 후 부른다.
 * 실시간 갱신 신호(`chats`)는 live-updates/refresh.ts가 같은 쿼리를 묶어서 무효화한다.
 */
export function invalidateChatUnread(client: QueryClient) {
  return Promise.all([
    client.invalidateQueries({ queryKey: chatKeys.unread }),
    client.invalidateQueries({ queryKey: chatKeys.threads }),
  ])
}
