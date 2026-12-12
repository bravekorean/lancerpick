import { useCallback, useEffect, useRef, useState, type PropsWithChildren } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { useCurrentMember } from '../../auth/queries'
import { captureAccountScope } from '../../auth/session'
import { ChatWorkspaceContext } from '../workspace'
import { validChatSequence } from '../validation'
import { markChatRead } from '../api'
import { invalidateChatUnread, useChatUnreadCount } from '../queries'
import { READ_RETRY_DELAY_MS, READ_RETRY_LIMIT, readToSend, retryableReadFailure } from '../unread'
import { ChatDock } from './ChatDock'

export interface ChatWorkspaceState {
  memberId: string
  scope: () => boolean
  orderId: string | null
  minimized: boolean
}

export function ChatWorkspaceProvider({ children }: PropsWithChildren) {
  const member = useCurrentMember()
  const client = useQueryClient()
  const trigger = useRef<HTMLButtonElement>(null)
  const [request, setRequest] = useState<ChatWorkspaceState | null>(null)
  const available = !!member.data && !member.isError
  const visible = available && request && request.memberId === member.data?.id && request.scope() ? request : null
  const memberId = member.data?.id ?? ''
  const unread = useChatUnreadCount(memberId, available)
  const unreadCount = unread.isError ? undefined : unread.data?.count
  // 계정·주문별로 마지막으로 보낸 읽음 순번. 같은 방을 계속 보고 있어도 순번이 커질 때만 요청한다.
  const sentReads = useRef(new Map<string, string>())
  const retryTimers = useRef(new Set<ReturnType<typeof setTimeout>>())
  useEffect(() => {
    const timers = retryTimers.current
    return () => {
      for (const timer of timers) clearTimeout(timer)
      timers.clear()
    }
  }, [])
  const markRead = useCallback(
    (orderId: string, sequence: string, own: boolean) => {
      if (!memberId) return
      const key = `${memberId}:${orderId}`
      const previous = sentReads.current.get(key)
      if (!readToSend(sequence, own, previous)) return
      sentReads.current.set(key, sequence)
      const scope = captureAccountScope(client)
      const attempt = (count: number) => {
        markChatRead(orderId, sequence, scope)
          .then(() => {
            if (scope()) void invalidateChatUnread(client)
          })
          .catch((error: unknown) => {
            // 다른 순번이 이미 나갔으면 그 요청에 맡긴다. 통신 오류·5xx는 같은 순번으로 다시 보낸다.
            if (sentReads.current.get(key) !== sequence) return
            if (scope() && count < READ_RETRY_LIMIT && retryableReadFailure(error)) {
              const timer = setTimeout(() => {
                retryTimers.current.delete(timer)
                if (scope() && sentReads.current.get(key) === sequence) attempt(count + 1)
              }, READ_RETRY_DELAY_MS)
              retryTimers.current.add(timer)
              return
            }
            // 재시도하지 않거나 한도를 넘으면 되돌려서 다음 표시 때 같은 순번을 다시 보낼 수 있게 한다.
            if (previous === undefined) sentReads.current.delete(key)
            else sentReads.current.set(key, previous)
          })
      }
      attempt(1)
    },
    [client, memberId],
  )
  function open(orderId: string | null) {
    if (!available || !member.data || (orderId !== null && !validChatSequence(orderId))) return
    setRequest({
      memberId: member.data.id,
      scope: captureAccountScope(client),
      orderId,
      minimized: false,
    })
  }
  function minimize() {
    setRequest((value) => (value ? { ...value, minimized: true } : value))
    trigger.current?.focus()
  }
  function close() {
    setRequest(null)
    trigger.current?.focus()
  }
  return (
    <ChatWorkspaceContext.Provider
      value={{
        available,
        unreadCount,
        markRead,
        expanded: !!visible && !visible.minimized,
        trigger,
        toggle: () => {
          if (visible && !visible.minimized) minimize()
          else if (visible) setRequest({ ...visible, minimized: false })
          else open(null)
        },
        openChat: open,
        minimize,
      }}
    >
      {children}
      {visible && (
        <ChatDock
          key={visible.memberId}
          state={visible}
          onSelect={(orderId) => setRequest((value) => (value ? { ...value, orderId, minimized: false } : value))}
          onMinimize={minimize}
          onClose={close}
          onRestore={() => setRequest((value) => (value ? { ...value, minimized: false } : value))}
        />
      )}
    </ChatWorkspaceContext.Provider>
  )
}
