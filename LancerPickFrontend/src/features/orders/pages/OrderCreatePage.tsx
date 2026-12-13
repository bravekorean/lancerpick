import { PhotoGrid, PhotoPicker } from '../components/PhotoPicker'
import { usePhotos } from '../usePhotos'
import { loginPath } from '../../auth/session'
import { BackLink } from '../../../shared/components/BackLink'
import { useOrderEntryMember } from '../queries'
import { useRef, useState, type FormEvent } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router'
import { ApiError, isUnauthorized } from '../../../shared/api/client'
import { AsyncState } from '../../../shared/components/AsyncState'
import { Button } from '../../../shared/components/Button'
import { formatWon } from '../../../shared/lib/format'
import { useProductDetail } from '../../products/queries'
import { orderMinimumNotice } from '../../products/orderMinimum'
import { getMemberSession } from '../../auth/api'
import type { Member } from '../../auth/types'
import type { ProductDetail } from '../../products/types'
import { createOrder, prepareOrderInput, type CreateOrderInput } from '../create'
import { readOrderAttempt, saveOrderAttempt, clearOrderAttempt, isDefinitiveOrderRejection } from '../attempt'
import styles from './OrderCreatePage.module.css'
import { useMountedRef } from '../../../shared/lib/useMountedRef'

export function OrderCreatePage() {
  const { id = '' } = useParams()
  const location = useLocation()
  const member = useOrderEntryMember()
  const product = useProductDetail(id)
  if (isUnauthorized(member.error))
    return (
      <section className={styles.page}>
        <BackLink to={`/products/${id}`}>상품 상세</BackLink>
        <h1>로그인이 필요해요</h1>
        <Link to={loginPath(location.pathname + location.search)}>로그인으로 이동</Link>
      </section>
    )
  if (member.isError || product.isError)
    return (
      <section className={styles.page}>
        <BackLink to={`/products/${id}`}>상품 상세</BackLink>
        <AsyncState
          title="주문 정보를 불러오지 못했어요"
          error={member.error ?? product.error}
          onRetry={() => {
            void member.refetch()
            void product.refetch()
          }}
        />
      </section>
    )
  if (!member.data || !product.data) return <AsyncState title="주문 정보를 확인하고 있어요" />
  if (member.data.id === product.data.seller.id)
    return (
      <section className={styles.page}>
        <BackLink to={`/products/${id}`}>상품 상세</BackLink>
        <h1>내 상품에는 주문할 수 없어요</h1>
      </section>
    )
  return (
    <section className={styles.page}>
      <BackLink to={`/products/${id}`}>상품 상세</BackLink>
      <h1>주문 요청 작성</h1>
      <div hidden={member.isFetching || product.isFetching}>
        <OrderForm
          key={`${member.data.id}:${id}`}
          member={member.data}
          product={product.data}
          checking={member.isFetching || product.isFetching}
        />
      </div>
    </section>
  )
}

function OrderForm({ member, product, checking }: { member: Member; product: ProductDetail; checking: boolean }) {
  const navigate = useNavigate()
  const photos = usePhotos()
  const [requirements, setRequirements] = useState('')
  const [restored] = useState(() => {
    try {
      return {
        input: typeof window === 'undefined' ? null : readOrderAttempt(sessionStorage, member.id, product.id),
        failed: false,
      }
    } catch {
      return { input: null, failed: true }
    }
  })
  const [attempt, setAttempt] = useState<CreateOrderInput | null>(restored.input)
  const minimumNotice = orderMinimumNotice(product)
  // 서버는 이미 만들어진 주문의 같은 요청 키 재확인을 신규 주문 검증보다 먼저 처리한다.
  const belowMinimum = minimumNotice !== null && !attempt
  const [error, setError] = useState('')
  const [pending, setPending] = useState(false)
  const [blocked, setBlocked] = useState(restored.failed)
  const [rejected, setRejected] = useState(false)
  const inFlight = useRef(false)
  const active = useMountedRef()
  async function submit(event: FormEvent) {
    event.preventDefault()
    if (photos.pending || inFlight.current || checking || blocked || belowMinimum) return
    let input: CreateOrderInput
    try {
      input =
        attempt ??
        prepareOrderInput({
          productId: product.id,
          expectedProductVersion: product.version,
          requirements,
          photoIds: photos.ids,
          requestKey: crypto.randomUUID(),
        })
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : '입력값을 확인해 주세요.')
      return
    }
    inFlight.current = true
    setPending(true)
    setError('')
    try {
      const current = await getMemberSession()
      if (!active.current) return
      if (current.id !== member.id) {
        setBlocked(true)
        throw new Error('로그인 계정이 바뀌었어요. 로그인 상태를 다시 확인해 주세요.')
      }
      // 재확인 정보를 저장하지 못하면 주문 POST를 시작하지 않는다.
      saveOrderAttempt(sessionStorage, member.id, input)
      setAttempt(input)
      // 결과가 불확실하면 같은 요청(같은 사진)으로 재확인하므로 화면을 떠나도 사진을 지우지 않는다.
      photos.release()
      const order = await createOrder(input)
      clearOrderAttempt(sessionStorage, member.id, input.productId)
      if (!active.current) return
      navigate(`/orders/${order.id}`, { replace: true })
    } catch (cause) {
      if (cause instanceof ApiError && [400, 401, 403, 404, 409].includes(cause.status)) {
        if (cause.status === 409 && cause.code === 'MEDIA_UNAVAILABLE') {
          // 주문 전체가 롤백된 경우에만 재확인 잠금을 풀어 사진을 교체한다.
          try {
            clearOrderAttempt(sessionStorage, member.id, input.productId)
            setAttempt(null)
            setRequirements(input.requirements)
            photos.reclaim()
            photos.markUnavailable(cause, input.photoIds ?? [])
            setError('사용할 수 없는 사진이 있어요. 표시된 사진을 지우거나 다시 올려 주세요.')
          } catch {
            setBlocked(true)
            setRejected(true)
            setError('저장된 요청을 정리하지 못했어요. 주문 내역을 확인해 주세요.')
          }
          return
        }
        setBlocked(true)
        setRejected(isDefinitiveOrderRejection(cause.status, cause.code))
        // 주문이 만들어지지 않은 것이 확정되면 남은 사진은 이 화면을 떠날 때 지운다.
        if (isDefinitiveOrderRejection(cause.status, cause.code)) photos.reclaim()
        setError(`${cause.message} 상품과 주문 내역을 다시 확인해 주세요.`)
      } else
        setError(
          `${cause instanceof Error ? cause.message : '연결을 확인해 주세요.'} 주문 결과가 불확실할 수 있어요. 주문 내역을 먼저 확인하거나 같은 요청으로 재확인해 주세요.`,
        )
    } finally {
      inFlight.current = false
      setPending(false)
    }
  }
  return (
    <form onSubmit={submit} className={styles.form}>
      <div className={styles.summary}>
        <h2>{product.title}</h2>
        <p>판매자 {product.seller.displayName}</p>
        <p>
          {formatWon(product.priceAmount)} · 작업 기간 {product.durationDays}일
        </p>
        <h3>작업 범위</h3>
        <p>{product.scopeDescription}</p>
        <h3>준비사항</h3>
        <p>{product.preparationDescription}</p>
      </div>
      <label htmlFor="order-requirements">요구사항 (필수, 공백 정리 후 최대 5,000자)</label>
      <textarea
        id="order-requirements"
        value={attempt?.requirements ?? requirements}
        onChange={(event) => setRequirements(event.target.value)}
        disabled={pending || !!attempt || checking || blocked || belowMinimum}
        rows={8}
      />
      {attempt ? (
        <PhotoGrid ids={attempt.photoIds} />
      ) : (
        <PhotoPicker
          targetId={product.id}
          purpose="REQUEST"
          photos={photos}
          disabled={pending || checking || blocked || belowMinimum}
        />
      )}
      <p>판매자 수락 후 거래 조건을 확인하고 결제해요. 지금은 주문 요청만 보내요.</p>
      {minimumNotice && <p>{minimumNotice}</p>}
      {restored.failed && <p role="alert">저장된 요청을 읽지 못했어요. 새 주문 전 내 주문 내역을 확인해 주세요.</p>}
      {error && <p role="alert">{error}</p>}
      {rejected && (
        <Button
          variant="secondary"
          onClick={() => {
            try {
              clearOrderAttempt(sessionStorage, member.id, product.id)
              navigate(`/products/${product.id}`)
            } catch {
              setError('저장 정보를 정리하지 못했어요. 주문 내역을 먼저 확인해 주세요.')
            }
          }}
        >
          거절된 요청 정리 후 상품 다시 확인
        </Button>
      )}
      {attempt && (
        <p>
          같은 요청의 중복 생성을 막기 위해 입력을 잠갔어요. 새로고침하거나 화면을 나가기 전 주문 내역에서 결과를 확인해
          주세요.
        </p>
      )}
      <div className={styles.actions}>
        <Button type="submit" disabled={photos.pending || pending || checking || blocked || belowMinimum}>
          {pending ? '주문 확인 중…' : attempt ? '같은 요청으로 재확인' : '주문 요청 보내기'}
        </Button>
        <Link to="/orders?side=BUYER">내 주문 확인</Link>
      </div>
    </form>
  )
}
