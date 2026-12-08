import { useMutation, useQueryClient } from '@tanstack/react-query'
import { Link, useLocation, useSearchParams } from 'react-router'
import { isUnauthorized } from '../../../shared/api/client'
import { captureAccountScope, loginPath } from '../../auth/session'
import { notificationReadOptions, useNotifications } from '../queries'
import { NotificationRow } from '../components/NotificationRow'
import styles from './Notifications.module.css'
import { Pager } from '../../../shared/components/Pager'
import { PageHeading } from '../../../shared/components/PageHeading'
import { AsyncState } from '../../../shared/components/AsyncState'
import { parsePageParam } from '../../../shared/lib/pageParam'

export { NotificationReadError } from '../components/NotificationRow'

export function NotificationsPage() {
  const [params, setParams] = useSearchParams()
  const page = parsePageParam(params.get('page'))
  // 알 수 없는 필터 값은 전체로 본다. 필터를 바꾸면 첫 페이지부터 다시 본다.
  const unreadOnly = params.get('filter') === 'unread'
  const showPage = (next: number, unread = unreadOnly) => {
    const search: Record<string, string> = {}
    if (unread) search.filter = 'unread'
    if (next > 0) search.page = String(next)
    setParams(search)
  }
  const client = useQueryClient()
  // 변경 요청은 자동 재시도하지 않는다. 결과와 무관하게 서버 상태를 다시 조회한다.
  const readAll = useMutation(notificationReadOptions(client))
  return (
    <section className={styles.notifications}>
      <PageHeading eyebrow="NOTIFICATIONS" title="알림">
        <p>거래 진행과 계정 관련 알림을 확인해요. 알림을 누르면 읽음으로 표시돼요.</p>
      </PageHeading>
      <div className={styles.toolbar}>
        <div role="group" aria-label="알림 보기" className={styles.filters}>
          <button type="button" className={styles.chip} aria-pressed={!unreadOnly} onClick={() => showPage(0, false)}>
            전체
          </button>
          <button type="button" className={styles.chip} aria-pressed={unreadOnly} onClick={() => showPage(0, true)}>
            읽지 않음
          </button>
        </div>
        <button
          type="button"
          className={styles.secondary}
          disabled={readAll.isPending}
          onClick={() => readAll.mutate(captureAccountScope(client))}
        >
          {readAll.isPending ? '처리 중…' : '모두 읽음'}
        </button>
        {readAll.isError && readAll.variables?.() && (
          <span role="alert">읽음 처리 결과를 확인하지 못했어요. 목록을 다시 확인해 주세요.</span>
        )}
      </div>
      <NotificationList page={page} unreadOnly={unreadOnly} onPageChange={(next) => showPage(next)} />
    </section>
  )
}

function NotificationList({
  page,
  unreadOnly,
  onPageChange,
}: {
  page: number
  unreadOnly: boolean
  onPageChange: (page: number) => void
}) {
  const location = useLocation()
  const query = useNotifications(page, unreadOnly)
  if (isUnauthorized(query.error))
    return (
      <p className={styles.notice}>
        로그인하면 알림을 확인할 수 있어요. <Link to={loginPath(location.pathname + location.search)}>로그인</Link>
      </p>
    )
  if (query.isError)
    return (
      <AsyncState
        title="알림을 불러오지 못했어요"
        description="잠시 후 다시 조회해 주세요."
        error={query.error}
        onRetry={() => {
          void query.refetch()
        }}
      />
    )
  if (!query.data) return <AsyncState title="알림을 불러오는 중이에요" />
  return (
    <>
      {query.data.items.length === 0 ? (
        <p className={styles.empty}>{unreadOnly ? '읽지 않은 알림이 없어요.' : '받은 알림이 없어요.'}</p>
      ) : (
        <ul className={styles.list}>
          {query.data.items.map((item) => (
            <NotificationRow key={item.id} item={item} />
          ))}
        </ul>
      )}
      <Pager
        page={page}
        totalPages={query.data.totalPages}
        busy={query.isFetching}
        onPage={onPageChange}
        label="알림 페이지"
      />
    </>
  )
}
