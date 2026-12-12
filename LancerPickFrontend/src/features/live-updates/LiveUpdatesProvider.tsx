import { useEffect, useState, type PropsWithChildren } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { useCurrentMember } from '../auth/queries'
import { captureAccountScope, memberQueryKey } from '../auth/session'
import { createMemberSocket } from '../order-chat/realtime'
import { LiveConnectionContext } from './context'
import { createLiveRefresh, readLiveUpdate } from './refresh'

export function LiveUpdatesProvider({ children }: PropsWithChildren) {
  const member = useCurrentMember()
  const memberId = member.isError ? undefined : member.data?.id
  const client = useQueryClient()
  const [connection, setConnection] = useState<{
    memberId: string
    socket: ReturnType<typeof createMemberSocket>
    connected: boolean
    isCurrent: () => boolean
  } | null>(null)

  useEffect(() => {
    if (!memberId) return
    let active = true
    const account = captureAccountScope(client)
    const isCurrent = () => active && account()
    const socket = createMemberSocket(memberId, {}, isCurrent)
    const refresh = createLiveRefresh(client, isCurrent, () => document.visibilityState === 'visible')
    socket.listen('/user/queue/live-updates', (frame) => {
      const update = readLiveUpdate(frame.body)
      if (update?.authorizationRestored) socket.notifyAuthorizationRestored()
      if (update) refresh.enqueue(update)
    })
    socket.observe((state) => {
      // 연결 초기화가 동기적으로 상태를 보고해도 effect를 정리한 계정에는 적용하지 않는다.
      queueMicrotask(() => {
        if (!isCurrent()) return
        setConnection({ memberId, socket, connected: state === 'connected', isCurrent })
        if (state === 'connected') refresh.reconcile()
        if (state === 'auth-required') void client.invalidateQueries({ queryKey: memberQueryKey })
      })
    })
    const visible = () => {
      if (document.visibilityState === 'visible') refresh.reconcile()
    }
    document.addEventListener('visibilitychange', visible)
    window.addEventListener('online', socket.retryWhenOnline)
    socket.start()
    return () => {
      active = false
      refresh.stop()
      socket.stop()
      document.removeEventListener('visibilitychange', visible)
      window.removeEventListener('online', socket.retryWhenOnline)
    }
  }, [client, memberId])

  const current = connection?.memberId === memberId && connection?.isCurrent() ? connection : null
  return <LiveConnectionContext.Provider value={current}>{children}</LiveConnectionContext.Provider>
}
