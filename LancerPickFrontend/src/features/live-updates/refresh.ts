import type { QueryClient, QueryKey } from '@tanstack/react-query'
import { validChatSequence } from '../order-chat/validation.ts'

type Update = { orderIds: string[]; allOrders: boolean; notifications: boolean; authorizationRestored?: boolean }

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
      ('authorizationRestored' in data && typeof data.authorizationRestored !== 'boolean')
    )
      return
    const update = { orderIds: data.orderIds, allOrders: data.allOrders, notifications: data.notifications }
    return 'authorizationRestored' in data && data.authorizationRestored
      ? { ...update, authorizationRestored: true }
      : update
  } catch {
    return
  }
}

function matches(key: QueryKey, allOrders: boolean, orderIds: Set<string>, notifications: boolean) {
  if (key[0] === 'notifications') return notifications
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

/** 변화량만 모아 재조회하고, 요청이 끝나기 전에는 후속 신호를 한 번으로 합친다. */
export function createLiveRefresh(client: QueryClient, isCurrent: () => boolean, isVisible: () => boolean) {
  let timer: ReturnType<typeof setTimeout> | undefined
  let running = false
  let stopped = false
  let nextFlushAt = 0
  let notifications = false
  let allOrders = false
  const orderIds = new Set<string>()

  function schedule() {
    if (stopped || running || timer !== undefined || !isCurrent() || !isVisible()) return
    if (!notifications && !allOrders && orderIds.size === 0) return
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
    orderIds.clear()
    notifications = false
    allOrders = false
    running = true
    nextFlushAt = Date.now() + 1000
    try {
      await client.invalidateQueries({ predicate: ({ queryKey }) => matches(queryKey, everything, ids, alerts) })
    } finally {
      running = false
      schedule()
    }
  }

  function enqueue(update: Update) {
    if (stopped || !isCurrent()) return
    notifications ||= update.notifications
    allOrders ||= update.allOrders
    if (!allOrders) {
      for (const id of update.orderIds) orderIds.add(id)
      allOrders = orderIds.size > 16
    }
    if (allOrders) orderIds.clear()
    schedule()
  }

  return {
    enqueue,
    reconcile() {
      enqueue({ orderIds: [], allOrders: true, notifications: true })
    },
    stop() {
      stopped = true
      globalThis.clearTimeout(timer)
      orderIds.clear()
    },
  }
}
