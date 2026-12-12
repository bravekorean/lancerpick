/**
 * 서버 읽음 위치 기준의 안 읽은 대화방 표시.
 * 읽음 처리는 화면에 실제로 표시한 마지막 순번만 보내고, 이미 보낸 순번 이하이면 다시 보내지 않는다.
 */
import { ApiError } from '../../shared/api/client.ts'
import { validChatSequence } from './validation.ts'

/** 실패한 읽음 요청을 같은 순번으로 다시 보내는 횟수와 간격. */
export const READ_RETRY_LIMIT = 3
export const READ_RETRY_DELAY_MS = 5_000

/** 이미 보낸 순번보다 클 때만 true. 순번은 BIGINT 문자열이므로 BigInt로 비교한다. */
export function shouldSendRead(sequence: string | undefined, lastSent: string | undefined) {
  if (sequence === undefined || !validChatSequence(sequence)) return false
  return lastSent === undefined || BigInt(sequence) > BigInt(lastSent)
}

/**
 * 마지막으로 표시한 메시지가 내 것이면 서버가 전송 때 이미 읽음 위치를 올렸으므로 보통은 보내지 않는다.
 * 다만 이번 화면에서 그 방에 처음 보내는 경우에는 한 번 보낸다. 구버전 서버가 읽음 행 없이 저장한 방도
 * 열면 복구되게 하기 위해서다.
 */
export function readToSend(sequence: string | undefined, own: boolean, lastSent: string | undefined) {
  if (own && lastSent !== undefined) return false
  return shouldSendRead(sequence, lastSent)
}

/** 통신 오류·5xx만 같은 순번으로 다시 보낸다. 400·401·403·404와 계정 전환 취소는 다시 보내지 않는다. */
export function retryableReadFailure(error: unknown) {
  if (error instanceof ApiError) return error.status >= 500
  return !(error instanceof Error && error.name === 'AbortError')
}
