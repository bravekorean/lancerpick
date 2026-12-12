import { createContext, useContext } from 'react'
import type { MemberSocket } from '../order-chat/realtime.ts'

type LiveConnection = { socket: MemberSocket; connected: boolean }

export const LiveConnectionContext = createContext<LiveConnection | null>(null)

export function useLiveConnection() {
  return useContext(LiveConnectionContext)
}

// 탭마다 주기를 조금 달리해 같은 시점에 복구 조회가 몰리지 않게 한다.
const jitter = Math.floor(Math.random() * 5_000)

export function useLiveRefreshInterval() {
  const connection = useLiveConnection()
  return (connection?.connected ? 60_000 : 15_000) + jitter
}
