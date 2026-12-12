import { Icon } from '../../../shared/components/Icon'
import { unreadBadge } from '../../notifications/messages'
import { useChatWorkspace } from '../workspace'
import styles from './ChatWorkspace.module.css'

export function ChatEntry({ orderId }: { orderId?: string }) {
  const workspace = useChatWorkspace()
  const badge = orderId ? null : unreadBadge(workspace?.unreadCount)
  return (
    <button
      type="button"
      className={orderId ? styles.entry : styles.headerEntry}
      ref={orderId ? undefined : workspace?.trigger}
      disabled={!workspace?.available}
      aria-expanded={orderId ? undefined : (workspace?.expanded ?? false)}
      aria-label={badge ? `메시지, 안 읽은 대화 ${badge}개` : undefined}
      aria-haspopup="dialog"
      onClick={() => (orderId ? workspace?.openChat(orderId) : workspace?.toggle())}
    >
      {!orderId && (
        <span className={styles.headerIcon}>
          <Icon name="message" size={22} />
          {badge && (
            <span className={styles.unreadBadge} aria-hidden="true">
              {badge}
            </span>
          )}
        </span>
      )}
      {orderId ? '이 주문 대화하기' : '메시지'}
    </button>
  )
}
