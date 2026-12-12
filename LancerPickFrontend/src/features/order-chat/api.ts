import { apiRequest } from '../../shared/api/client.ts'
import type { PageResponse } from '../../shared/api/types.ts'
import { prepareChatMessage, validChatSequence } from './validation.ts'
import type {
  ChatCsrfToken,
  ChatThread,
  ChatUnreadCount,
  ChatMessage,
  ChatMessagesOptions,
  ChatMessagesPage,
  SendChatMessageInput,
} from './types.ts'

export function getChatThreads(q: string, page: number, signal?: AbortSignal) {
  if (!Number.isInteger(page) || page < 0 || page > 2147483647 || [...q].length > 100)
    throw new Error('대화 목록 조회 조건을 확인해 주세요.')
  const params = new URLSearchParams({ page: String(page), size: '20' })
  if (q) params.set('q', q)
  return apiRequest<PageResponse<ChatThread>>(`/me/order-chats?${params}`, {
    signal,
    cache: 'no-store',
  })
}

/** 상대방의 안 읽은 메시지가 있는 대화방 수. 메시지 개수가 아니다. */
export function getChatUnreadCount(signal?: AbortSignal) {
  return apiRequest<ChatUnreadCount>('/me/order-chats/unread-count', { signal, cache: 'no-store' })
}

/** 화면에 표시한 마지막 순번까지 읽음 처리한다. 서버는 읽음 위치를 앞으로만 옮기므로 다시 보내도 안전하다. */
export function markChatRead(orderId: string, sequence: string, isCurrentAccount?: () => boolean) {
  if (!validChatSequence(orderId) || !validChatSequence(sequence)) throw new Error('읽음 처리 조건을 확인해 주세요.')
  return apiRequest<void>(`/orders/${orderId}/chat/read`, {
    method: 'PUT',
    json: { sequence },
    isCurrentAccount,
  })
}

/** 소켓 연결마다 새 마스킹 토큰을 받아 이전 세션의 CONNECT 토큰을 재사용하지 않는다. */
export function getChatCsrfToken(signal?: AbortSignal) {
  return apiRequest<ChatCsrfToken>('/auth/csrf', { signal, cache: 'no-store' })
}

function messagesPath(orderId: string) {
  if (!validChatSequence(orderId)) throw new Error('주문 번호를 확인해 주세요.')
  return `/orders/${orderId}/chat/messages`
}

export function getChatMessages(orderId: string, options: ChatMessagesOptions = {}, signal?: AbortSignal) {
  const path = messagesPath(orderId)
  const { beforeSequence, afterSequence, limit = 50 } = options
  if (
    !Number.isInteger(limit) ||
    limit < 1 ||
    limit > 100 ||
    (beforeSequence !== undefined && !validChatSequence(beforeSequence)) ||
    (afterSequence !== undefined && !validChatSequence(afterSequence, true)) ||
    (beforeSequence !== undefined && afterSequence !== undefined)
  ) {
    throw new Error('대화 조회 조건을 확인해 주세요.')
  }
  const params = new URLSearchParams({ limit: String(limit) })
  if (beforeSequence !== undefined) params.set('beforeSequence', beforeSequence)
  if (afterSequence !== undefined) params.set('afterSequence', afterSequence)
  return apiRequest<ChatMessagesPage>(`${path}?${params}`, {
    signal,
    cache: 'no-store',
  })
}

export function sendChatMessage(orderId: string, input: SendChatMessageInput, isCurrentAccount?: () => boolean) {
  return apiRequest<ChatMessage>(messagesPath(orderId), {
    method: 'POST',
    json: prepareChatMessage(input),
    isCurrentAccount,
  })
}
