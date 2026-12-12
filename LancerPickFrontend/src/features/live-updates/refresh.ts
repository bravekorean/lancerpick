import type { QueryClient, QueryKey } from '@tanstack/react-query'
import { validChatSequence } from '../order-chat/validation.ts'

type Update = {
  orderIds: string[]
  allOrders: boolean
  notifications: boolean
  /** 안 읽은 대화방 수·대화 목록 재조회. 이 필드가 없던 서버의 프레임도 받으므로 선택 항목이다. */
  chats?: boolean
  authorizationRestored?: boolean
}

export function readLiveUpdate(body: string): Update | undefined {
  try {
    const data: unknown = JSON.parse(body)
    if (
      !data ||
      typeof data !== 'object' ||
      !('orderIds' in data) ||
      !('allOrders' in data) ||
      !('notifications' in data) ||
      !Array.isArray(data.orderIds) ||
      data.orderIds.length > 16 ||
      !data.orderIds.every((id) => typeof id === 'string' && validChatSequence(id)) ||
      typeof data.allOrders !== 'boolean' ||
      typeof data.notifications !== 'boolean' ||
      ('chats' in data && typeof data.chats !== 'boolean') ||
      ('authorizationRestored' in data && typeof data.authorizationRestored !== 'boolean')
    )
      return
    const update: Update = { orderIds: data.orderIds, allOrders: data.allOrders, notifications: data.notifications }
    if ('chats' in data && data.chats) update.chats = true
    return 'authorizationRestored' in data && data.authorizationRestored
      ? { ...update, authorizationRestored: true }
      : update
  } catch {
    return
  }
}

function matches(key: QueryKey, allOrders: boolean, orderIds: Set<string>, notifications: boolean, chats: boolean) {
  if (key[0] === 'notifications') return notifications
  // invalidateChatUnread와 같은 범위(배지 숫자·대화 목록). 열린 대화의 메시지는 채팅 구독이 맡는다.
  if (key[0] === 'order-chat') return chats && (key[1] === 'unread' || key[1] === 'threads')
  if (key[0] !== 'wallet' || (!allOrders && orderIds.size === 0)) return false
  switch (key[1]) {
    case 'orders':
      return true
    case 'order':
    case 'order-funds':
    case 'order-review-timer':
      return allOrders || orderIds.has(String(key[2]))
    case 'contract':
      return allOrders || orderIds.has(String(key[3]))
    default:
      return false
  }
}

/** 끊겼다가 다시 연결된 뒤 전체 재조회를 미룰 시간(5~10초). 서버 재시작 뒤 탭들의 재조회가 한꺼번에 몰리지 않게 한다. */
export const RECONNECT_RECONCILE_MIN_MS = 5_000
export const RECONNECT_RECONCILE_SPREAD_MS = 5_000
export function reconnectReconcileDelay(random: number) {
  return RECONNECT_RECONCILE_MIN_MS + Math.floor(Math.min(Math.max(random, 0), 0.999) * RECONNECT_RECONCILE_SPREAD_MS)
}

/** 변화량만 모아 재조회하고, 요청이 끝나기 전에는 후속 신호를 한 번으로 합친다. */
export function createLiveRefresh(client: QueryClient, isCurrent: () => boolean, isVisible: () => boolean) {
  let timer: ReturnType<typeof setTimeout> | undefined
  let laterTimer: ReturnType<typeof setTimeout> | undefined
  let running = false
  let stopped = false
  let nextFlushAt = 0
  let notifications = false
  let chats = false
  let allOrders = false
  const orderIds = new Set<string>()

  function schedule() {
    if (stopped || running || timer !== undefined || !isCurrent() || !isVisible()) return
    if (!notifications && !chats && !allOrders && orderIds.size === 0) return
    timer = globalThis.setTimeout(
      () => {
        void flush()
      },
      Math.max(150, nextFlushAt - Date.now()),
    )
  }

  async function flush() {
    timer = undefined
    if (stopped || !isCurrent() || !isVisible()) return
    const ids = new Set(orderIds)
    const everything = allOrders
    const alerts = notifications
    const chatLists = chats
    orderIds.clear()
    notifications = false
    chats = false
    allOrders = false
    running = true
    nextFlushAt = Date.now() + 1000
    try {
      await client.invalidateQueries({
        predicate: ({ queryKey }) => matches(queryKey, everything, ids, alerts, chatLists),
      })
    } finally {
      running = false
      schedule()
    }
  }

  function enqueue(update: Update) {
    if (stopped || !isCurrent()) return
    notifications ||= update.notifications
    chats ||= update.chats === true
    allOrders ||= update.allOrders
    if (!allOrders) {
      for (const id of update.orderIds) orderIds.add(id)
      allOrders = orderIds.size > 16
    }
    if (allOrders) orderIds.clear()
    schedule()
  }

  // 재접속·화면 복귀·지연 복구가 모두 같은 범위를 맞추도록 한 곳에서 정한다.
  function reconcile() {
    enqueue({ orderIds: [], allOrders: true, notifications: true, chats: true })
  }

  return {
    enqueue,
    reconcile,
    /** ms 뒤 전체 재조회한다. 이미 예약돼 있으면 새로 잡지 않는다. 그 사이 신호는 기존 합치기 규칙으로 처리한다. */
    reconcileLater(ms: number) {
      if (stopped || laterTimer !== undefined) return
      laterTimer = globalThis.setTimeout(() => {
        laterTimer = undefined
        reconcile()
      }, ms)
    },
    stop() {
      stopped = true
      globalThis.clearTimeout(timer)
      globalThis.clearTimeout(laterTimer)
      laterTimer = undefined
      orderIds.clear()
    },
  }
}
