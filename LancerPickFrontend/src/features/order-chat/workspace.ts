import { createContext, useContext, type RefObject } from 'react'

export interface ChatWorkspace {
  /** 서버 기준 안 읽은 대화방 수. 조회 전·실패 시 undefined. */
  unreadCount: number | undefined
  /**
   * 화면에 표시한 마지막 메시지 순번까지 읽음 처리한다. 이미 보낸 순번 이하이면 요청하지 않는다.
   * own은 그 메시지가 내 것인지다. 내 메시지는 이번 화면에서 그 방에 처음 보낼 때만 요청한다.
   */
  markRead: (orderId: string, sequence: string, own: boolean) => void
  available: boolean
  expanded: boolean
  trigger: RefObject<HTMLButtonElement | null>
  toggle: () => void
  openChat: (orderId: string) => void
  minimize: () => void
}
export const ChatWorkspaceContext = createContext<ChatWorkspace | null>(null)
export function useChatWorkspace() {
  return useContext(ChatWorkspaceContext)
}
