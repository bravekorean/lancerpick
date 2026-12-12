/**
 * 서버 읽음 위치 기준의 안 읽은 대화방 표시.
 * 읽음 처리는 화면에 실제로 표시한 마지막 순번만 보내고, 이미 보낸 순번 이하이면 다시 보내지 않는다.
 */
import { validChatSequence } from './validation.ts'

/** 이미 보낸 순번보다 클 때만 true. 순번은 BIGINT 문자열이므로 BigInt로 비교한다. */
export function shouldSendRead(sequence: string | undefined, lastSent: string | undefined) {
  if (sequence === undefined || !validChatSequence(sequence)) return false
  return lastSent === undefined || BigInt(sequence) > BigInt(lastSent)
}
