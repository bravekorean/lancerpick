import type { Client, IMessage, StompSubscription, IPublishParams } from '@stomp/stompjs'
import { ApiError } from '../../shared/api/client.ts'
import { getMemberSession } from '../auth/api.ts'
import { getChatCsrfToken, getChatMessages } from './api.ts'
import { prepareChatMessage, validChatSequence } from './validation.ts'
import type {
  ChatConnectionState,
  ChatMessage,
  ChatMessagesPage,
  ChatSendError,
  SendChatMessageInput,
} from './types.ts'

interface ChatRealtimeOptions {
  orderId: string
  memberId: string
  lastSequence: string
  onState: (state: ChatConnectionState) => void
  onMessages: (messages: ChatMessage[], recovered?: ChatMessagesPage) => void
}

// 테스트에서 통신·시간만 교체한다. 실제 전송은 자동 재시도하지 않는다.
interface ChatRealtimeDependencies {
  createClient: () => Client | Promise<Client>
  session: typeof getMemberSession
  csrf: typeof getChatCsrfToken
  history: typeof getChatMessages
  socketUrl: () => string
  delay: typeof setTimeout
  cancel: typeof clearTimeout
  random: () => number
  visible: () => boolean
}

const defaults: ChatRealtimeDependencies = {
  createClient: async () => new (await import('@stomp/stompjs')).Client(),
  session: getMemberSession,
  csrf: getChatCsrfToken,
  history: getChatMessages,
  socketUrl: () => `${location.protocol === 'https:' ? 'wss:' : 'ws:'}//${location.host}/ws`,
  // 의존성 객체의 메서드로 호출해도 브라우저 타이머의 this는 전역 객체를 유지한다.
  delay: globalThis.setTimeout.bind(globalThis),
  cancel: globalThis.clearTimeout.bind(globalThis),
  random: Math.random,
  visible: () => typeof document === 'undefined' || document.visibilityState === 'visible',
}

/** 재시도 8회를 다 쓴 뒤에도 서버만 멈췄던 경우를 위해 느리게 다시 시도한다(60~90초, 보이는 탭만). */
export const OFFLINE_PROBE_MS = 60_000
export const OFFLINE_PROBE_JITTER_MS = 30_000
/** 탭이 다시 보일 때 오프라인이면 바로(0~2초) 한 번 시도한다. */
export const VISIBLE_PROBE_JITTER_MS = 2_000

/** 서버가 보낸 오류 상태를 쓴다. 상태가 없는 이전 형식 프레임은 기존처럼 저장 실패만 503, 나머지는 409로 본다. */
export function chatErrorStatus(error: Pick<ChatSendError, 'status' | 'code'>) {
  const { status } = error as { status?: unknown }
  if (typeof status === 'number' && Number.isInteger(status) && status >= 400 && status <= 599) return status
  return error.code === 'CHAT_SEND_FAILED' ? 503 : 409
}

function readMessage(body: string): ChatMessage | undefined {
  try {
    const value = JSON.parse(body) as ChatMessage
    if (
      value &&
      [value.id, value.orderId, value.senderId, value.sequence].every((item) => typeof item === 'string') &&
      validChatSequence(value.id) &&
      validChatSequence(value.orderId) &&
      validChatSequence(value.senderId) &&
      validChatSequence(value.sequence) &&
      typeof value.createdAt === 'string' &&
      Number.isFinite(Date.parse(value.createdAt))
    ) {
      prepareChatMessage(value)
      return value
    }
  } catch {
    /* 형식이 잘못된 프레임은 화면과 캐시에 넣지 않는다. */
  }
}

type SocketDestination = '/user/queue/chat' | '/user/queue/chat-errors' | '/user/queue/live-updates'
type FrameListener = (frame: IMessage) => void

/** 로그인 계정별 연결을 유지하고, 같은 목적지의 소비자들을 하나의 STOMP 구독에 연결한다. */
export function createMemberSocket(
  memberId: string,
  overrides: Partial<ChatRealtimeDependencies> = {},
  isCurrent = () => true,
) {
  const dependencies = { ...defaults, ...overrides }
  const abort = new AbortController()
  let stopped = false
  let blocked = false
  let state: ChatConnectionState = 'connecting'
  let attempts = 0
  let generation = 0
  let client: Client | undefined
  let retryTimer: ReturnType<typeof setTimeout> | undefined
  let probeTimer: ReturnType<typeof setTimeout> | undefined
  // 4429(연결 제한)로 끊긴 경우에는 자동으로 다시 시도하지 않는다.
  let limited = false
  let recoveryNoticeTimer: ReturnType<typeof setTimeout> | undefined
  const observers = new Set<(value: ChatConnectionState) => void>()
  const listeners = new Map<SocketDestination, Set<FrameListener>>()
  const subscriptions = new Map<SocketDestination, StompSubscription>()

  function setState(value: ChatConnectionState) {
    state = value
    for (const observe of observers) observe(value)
  }

  function cancelProbe() {
    dependencies.cancel(probeTimer)
    probeTimer = undefined
  }

  /** 오프라인 상태에서 한 번 다시 연결해 본다. 실패하면 disconnected가 다시 오프라인으로 두고 다음 시도를 잡는다. */
  function scheduleProbe(wait: number) {
    cancelProbe()
    if (stopped || blocked || limited || !isCurrent()) return
    probeTimer = dependencies.delay(() => {
      probeTimer = undefined
      if (stopped || blocked || limited || state !== 'offline' || !isCurrent()) return
      if (!dependencies.visible()) {
        scheduleProbe(OFFLINE_PROBE_MS + Math.floor(dependencies.random() * OFFLINE_PROBE_JITTER_MS))
        return
      }
      setState('connecting')
      void connect()
    }, wait)
  }

  function block() {
    if (stopped || blocked) return
    blocked = true
    cancelProbe()
    dependencies.cancel(retryTimer)
    dependencies.cancel(recoveryNoticeTimer)
    setState('auth-required')
    void client?.deactivate({ force: true })
  }

  function subscribe(destination: SocketDestination, socket: Client) {
    const subscription = socket.subscribe(destination, (frame) => {
      if (stopped || blocked || client !== socket || !isCurrent()) return
      for (const listener of listeners.get(destination) ?? []) listener(frame)
    })
    subscriptions.set(destination, subscription)
  }

  function disconnected(code?: number) {
    if (stopped || blocked || !isCurrent()) return
    subscriptions.clear()
    dependencies.cancel(recoveryNoticeTimer)
    recoveryNoticeTimer = undefined
    if (code === 4401 || code === 4403) {
      block()
      return
    }
    if (code === 4429 || attempts >= 8) {
      limited = code === 4429
      setState('offline')
      scheduleProbe(OFFLINE_PROBE_MS + Math.floor(dependencies.random() * OFFLINE_PROBE_JITTER_MS))
      return
    }
    setState('reconnecting')
    dependencies.cancel(retryTimer)
    const base = Math.min(30000, 1000 * 2 ** attempts++)
    const wait = base + Math.floor(dependencies.random() * Math.max(4000, base))
    retryTimer = dependencies.delay(() => {
      retryTimer = undefined
      void connect()
    }, wait)
  }

  async function connect() {
    if (stopped || blocked || !isCurrent()) return
    const attempt = ++generation
    const previous = client
    client = undefined
    subscriptions.clear()
    try {
      await previous?.deactivate({ force: true })
      if ((await dependencies.session(abort.signal)).id !== memberId) {
        if (attempt === generation) block()
        return
      }
      const csrf = await dependencies.csrf(abort.signal)
      if (stopped || blocked || attempt !== generation || !isCurrent()) return
      const next = await dependencies.createClient()
      if (stopped || blocked || attempt !== generation || !isCurrent()) return
      client = next
      next.configure({
        brokerURL: dependencies.socketUrl(),
        reconnectDelay: 0,
        connectionTimeout: 10000,
        heartbeatIncoming: 10000,
        heartbeatOutgoing: 10000,
        debug: () => {},
        connectHeaders: { [csrf.headerName]: csrf.token, 'X-Chat-Member-Id': memberId },
        onConnect: () => {
          if (stopped || blocked || client !== next || !isCurrent()) return
          attempts = 0
          limited = false
          cancelProbe()
          for (const destination of listeners.keys()) subscribe(destination, next)
          setState('connected')
        },
        onWebSocketClose: (event) => {
          if (client === next) disconnected(event.code)
        },
        onStompError: () => {
          if (client === next) block()
        },
      })
      next.activate()
    } catch (error) {
      if (stopped || attempt !== generation || !isCurrent()) return
      if (error instanceof ApiError && [401, 403].includes(error.status)) block()
      else disconnected()
    }
  }

  return {
    start: () => {
      void connect()
    },
    reconnect() {
      if (stopped || blocked || state === 'connected' || state === 'connecting') return
      dependencies.cancel(retryTimer)
      retryTimer = undefined
      cancelProbe()
      attempts = 0
      limited = false
      setState('connecting')
      void connect()
    },
    retryWhenOnline() {
      if (state === 'offline' && !limited && retryTimer === undefined) {
        cancelProbe()
        attempts = 0
        disconnected()
      }
    },
    /** 탭이 다시 보일 때 부른다. 오프라인(연결 제한 제외)이면 0~2초 뒤 한 번 시도한다. */
    retryWhenVisible() {
      if (state === 'offline' && !limited && retryTimer === undefined)
        scheduleProbe(Math.floor(dependencies.random() * VISIBLE_PROBE_JITTER_MS))
    },
    notifyAuthorizationRestored() {
      if (stopped || blocked || state !== 'connected' || recoveryNoticeTimer !== undefined) return
      recoveryNoticeTimer = dependencies.delay(
        () => {
          recoveryNoticeTimer = undefined
          if (!stopped && !blocked && state === 'connected' && isCurrent()) setState('connected')
        },
        Math.floor(dependencies.random() * 2000),
      )
    },
    observe(observer: (value: ChatConnectionState) => void) {
      observers.add(observer)
      observer(state)
      return () => {
        observers.delete(observer)
      }
    },
    listen(destination: SocketDestination, listener: FrameListener) {
      let registered = listeners.get(destination)
      if (!registered) {
        registered = new Set()
        listeners.set(destination, registered)
      }
      registered.add(listener)
      if (client && state === 'connected' && registered.size === 1) subscribe(destination, client)
      return () => {
        registered.delete(listener)
        if (registered.size) return
        listeners.delete(destination)
        const subscription = subscriptions.get(destination)
        subscriptions.delete(destination)
        subscription?.unsubscribe()
      }
    },
    isConnected: () => state === 'connected' && !stopped && !blocked && isCurrent(),
    publish(frame: IPublishParams) {
      if (!client || state !== 'connected' || stopped || blocked || !isCurrent())
        throw new Error('실시간 연결을 확인해 주세요.')
      client.publish(frame)
    },
    stop() {
      stopped = true
      abort.abort()
      cancelProbe()
      dependencies.cancel(retryTimer)
      dependencies.cancel(recoveryNoticeTimer)
      void client?.deactivate({ force: true })
      observers.clear()
      listeners.clear()
      subscriptions.clear()
    },
  }
}

export type MemberSocket = ReturnType<typeof createMemberSocket>

/** 소켓은 빠른 전달, DB 순번 조회는 누락 복구를 맡는다. */
export function createChatRealtime(
  options: ChatRealtimeOptions,
  overrides: Partial<ChatRealtimeDependencies> = {},
  shared?: MemberSocket,
) {
  const dependencies = { ...defaults, ...overrides }
  const socket = shared ?? createMemberSocket(options.memberId, overrides)
  const abort = new AbortController()
  let stopped = false
  let blocked = false
  let cursor = options.lastSequence
  let recoveryTimer: ReturnType<typeof setTimeout> | undefined
  let recovering: Promise<void> | undefined
  let unbind: (() => void)[] = []
  const pending = new Map<
    string,
    {
      resolve: (message: ChatMessage) => void
      reject: (error: Error) => void
      timer: ReturnType<typeof setTimeout>
    }
  >()

  function rejectPending() {
    for (const item of pending.values()) {
      dependencies.cancel(item.timer)
      item.reject(new Error('전송 결과를 다시 확인해 주세요.'))
    }
    pending.clear()
  }

  function block() {
    if (stopped || blocked) return
    blocked = true
    dependencies.cancel(recoveryTimer)
    rejectPending()
    options.onState('auth-required')
    if (!shared) socket.stop()
  }

  async function checkMember() {
    if ((await dependencies.session(abort.signal)).id !== options.memberId) {
      block()
      throw new Error('로그인 계정을 다시 확인해 주세요.')
    }
  }

  function accept(messages: ChatMessage[], recovered?: ChatMessagesPage) {
    if (stopped || blocked) return
    const ownOrder = messages.filter((message) => message.orderId === options.orderId)
    options.onMessages(ownOrder, recovered)
    for (const message of ownOrder) {
      if (message.senderId !== options.memberId) continue
      const item = pending.get(message.clientMessageId)
      if (!item) continue
      dependencies.cancel(item.timer)
      pending.delete(message.clientMessageId)
      item.resolve(message)
    }
  }

  function recover(): Promise<void> {
    if (stopped || blocked) return Promise.resolve()
    if (recovering) return recovering
    recovering = (async () => {
      await checkMember()
      // 실시간 프레임 순번으로 cursor를 건너뛰지 않는다. DB에서 연속 조회한 위치만 전진한다.
      for (;;) {
        const page = await dependencies.history(options.orderId, { afterSequence: cursor, limit: 100 }, abort.signal)
        if (stopped || blocked) return
        await checkMember()
        if (stopped || blocked) return
        accept(page.items, page)
        if (!page.hasMore) {
          if (BigInt(page.lastSequence) > BigInt(cursor)) cursor = page.lastSequence
          return
        }
        if (!page.nextCursor || BigInt(page.nextCursor) <= BigInt(cursor))
          throw new Error('대화 조회 위치를 확인해 주세요.')
        cursor = page.nextCursor
      }
    })()
      .catch((error: unknown) => {
        if (error instanceof ApiError && [401, 403, 404].includes(error.status)) block()
        // 통신 실패는 마지막 성공 cursor를 유지하여 다음 조회에서 이어 받는다.
      })
      .finally(() => {
        recovering = undefined
      })
    return recovering
  }

  function scheduleRecovery() {
    dependencies.cancel(recoveryTimer)
    if (stopped || blocked) return
    recoveryTimer = dependencies.delay(() => {
      void recover().finally(scheduleRecovery)
    }, 15000)
  }

  function receive(frame: IMessage) {
    const message = readMessage(frame.body)
    if (message) {
      accept([message])
      void recover()
    }
  }

  function receiveError(frame: IMessage) {
    try {
      const error = JSON.parse(frame.body) as ChatSendError
      if (error.orderId !== options.orderId || !error.clientMessageId) return
      const item = pending.get(error.clientMessageId)
      if (!item || typeof error.code !== 'string' || typeof error.message !== 'string') return
      dependencies.cancel(item.timer)
      pending.delete(error.clientMessageId)
      item.reject(
        new ApiError(chatErrorStatus(error), {
          code: error.code,
          message: error.message,
          fieldErrors: Array.isArray(error.fieldErrors) ? error.fieldErrors : [],
          traceId: typeof error.traceId === 'string' ? error.traceId : undefined,
        }),
      )
    } catch {
      /* 서버 원문이나 불완전한 오류는 표시하지 않는다. 타임아웃 후 DB 조회로 확인한다. */
    }
  }

  return {
    start() {
      unbind = [
        socket.listen('/user/queue/chat', receive),
        socket.listen('/user/queue/chat-errors', receiveError),
        socket.observe((state) => {
          if (state === 'auth-required') return block()
          if (stopped || blocked) return
          options.onState(state)
          if (state === 'connected') void recover()
          else rejectPending()
        }),
      ]
      if (!shared) socket.start()
      scheduleRecovery()
    },
    recover,
    isConnected: () => socket.isConnected() && !stopped && !blocked,
    send(input: SendChatMessageInput): Promise<ChatMessage> {
      const body = prepareChatMessage(input)
      if (!socket.isConnected() || stopped || blocked) return Promise.reject(new Error('실시간 연결을 확인해 주세요.'))
      if (pending.has(body.clientMessageId)) return Promise.reject(new Error('이미 전송 중이에요.'))
      return new Promise((resolve, reject) => {
        const timer = dependencies.delay(() => {
          pending.delete(body.clientMessageId)
          reject(new Error('전송 결과를 다시 확인해 주세요.'))
          void recover()
        }, 8000)
        pending.set(body.clientMessageId, { resolve, reject, timer })
        try {
          socket.publish({
            destination: `/app/orders/${options.orderId}/chat/messages`,
            body: JSON.stringify(body),
            headers: { 'content-type': 'application/json' },
          })
        } catch {
          dependencies.cancel(timer)
          pending.delete(body.clientMessageId)
          reject(new Error('전송 결과를 다시 확인해 주세요.'))
        }
      })
    },
    stop() {
      stopped = true
      abort.abort()
      dependencies.cancel(recoveryTimer)
      rejectPending()
      for (const cleanup of unbind) cleanup()
      if (!shared) socket.stop()
    },
  }
}
