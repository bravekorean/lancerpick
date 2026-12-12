import assert from 'node:assert/strict'
import { test } from 'node:test'
import { createLiveRefresh, readLiveUpdate, reconnectReconcileDelay } from '../src/features/live-updates/refresh.ts'
import { createMemberSocket } from '../src/features/order-chat/realtime.ts'

const update = (ids, notifications = false) => ({ orderIds: ids, allOrders: false, notifications })
const tick = () => new Promise((resolve) => setImmediate(resolve))
const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

test('one member socket shares destinations, removes only the last listener and ignores old accounts', async () => {
  const bindings = new Map()
  const seen = []
  let created = 0
  let current = true
  const fake = {
    configure(options) {
      Object.assign(this, options)
    },
    activate() {
      this.onConnect()
    },
    async deactivate() {},
    subscribe(destination, listener) {
      assert.equal(bindings.has(destination), false)
      bindings.set(destination, listener)
      return { unsubscribe: () => bindings.delete(destination) }
    },
  }
  const socket = createMemberSocket(
    '3',
    {
      createClient: () => {
        created++
        return fake
      },
      session: async () => ({ id: '3' }),
      csrf: async () => ({ headerName: 'X-CSRF-TOKEN', token: 'test' }),
      socketUrl: () => 'ws://test.invalid/ws',
    },
    () => current,
  )
  const unbindLive = socket.listen('/user/queue/live-updates', (frame) => seen.push(frame.body))
  const unbindFirst = socket.listen('/user/queue/chat', () => seen.push('first'))
  const unbindSecond = socket.listen('/user/queue/chat', () => seen.push('second'))
  socket.start()
  await tick()
  assert.equal(created, 1)
  assert.equal(bindings.size, 2)
  const chat = bindings.get('/user/queue/chat')
  chat({ body: '{}' })
  unbindFirst()
  chat({ body: '{}' })
  unbindSecond()
  assert.equal(bindings.has('/user/queue/chat'), false)
  current = false
  bindings.get('/user/queue/live-updates')({ body: 'late' })
  assert.deepEqual(seen, ['first', 'second', 'second'])
  unbindLive()
  socket.stop()
})

test('recovery rechecks on the same socket and spreads transient reconnects', async () => {
  const states = []
  const timers = []
  const clients = []
  let sessionChecks = 0
  const socket = createMemberSocket('3', {
    createClient() {
      const client = {
        configure(options) {
          Object.assign(this, options)
        },
        activate() {
          this.onConnect()
        },
        async deactivate() {},
      }
      clients.push(client)
      return client
    },
    session: async () => {
      sessionChecks++
      return { id: '3' }
    },
    csrf: async () => ({ headerName: 'X-CSRF-TOKEN', token: 'test' }),
    socketUrl: () => 'ws://test.invalid/ws',
    random: () => 0.75,
    delay(callback, ms) {
      const timer = { callback, ms }
      timers.push(timer)
      return timer
    },
    cancel(timer) {
      if (timer) timer.cancelled = true
    },
  })
  try {
    socket.observe((state) => states.push(state))
    socket.start()
    await tick()
    assert.equal(sessionChecks, 1)

    socket.notifyAuthorizationRestored()
    socket.notifyAuthorizationRestored()
    assert.deepEqual(
      timers.map(({ ms }) => ms),
      [1500],
    )
    assert.deepEqual(states, ['connecting', 'connected'])
    timers[0].callback()
    assert.deepEqual(states, ['connecting', 'connected', 'connected'])
    assert.equal(clients.length, 1)
    assert.equal(sessionChecks, 1)

    clients[0].onWebSocketClose({ code: 1013 })
    socket.retryWhenOnline()
    assert.equal(states.at(-1), 'reconnecting')
    assert.deepEqual(
      timers.map(({ ms }) => ms),
      [1500, 4000],
    )
    timers[1].callback()
    await tick()
    assert.equal(clients.length, 2)
    assert.equal(sessionChecks, 2)
    assert.equal(states.at(-1), 'connected')
  } finally {
    socket.stop()
  }
})

test('updates coalesce targeted queries and hold background events until foreground reconciliation', async () => {
  const scopes = []
  const keys = [
    ['notifications', 'unread'],
    ['wallet', 'orders'],
    ['wallet', 'order', '11'],
    ['wallet', 'order', '12'],
    ['wallet', 'order-funds', '11'],
    ['wallet', 'contract', '3', '11', 'current'],
    ['wallet', 'topup', '11'],
  ]
  let visible = true
  let complete
  const refresh = createLiveRefresh(
    {
      invalidateQueries({ predicate }) {
        scopes.push(keys.filter((queryKey) => predicate({ queryKey })))
        return new Promise((resolve) => {
          complete = resolve
        })
      },
    },
    () => true,
    () => visible,
  )
  try {
    refresh.enqueue(update(['11']))
    refresh.enqueue(update(['11'], true))
    await wait(200)
    assert.deepEqual(scopes, [[keys[0], keys[1], keys[2], keys[4], keys[5]]])
    refresh.enqueue(update(['12']))
    await wait(200)
    assert.equal(scopes.length, 1)
    visible = false
    complete()
    await tick()
    assert.equal(scopes.length, 1)
    visible = true
    refresh.reconcile()
    await wait(1000)
    assert.deepEqual(scopes[1], keys.slice(0, 6))
  } finally {
    refresh.stop()
    complete?.()
  }
})

test('live frames preserve string IDs and reject invalid or oversized payloads', () => {
  const valid = update(['9007199254740993'], true)
  assert.deepEqual(readLiveUpdate(JSON.stringify(valid)), valid)
  assert.equal(readLiveUpdate(JSON.stringify(update([11]))), undefined)
  assert.equal(readLiveUpdate(JSON.stringify(update(Array(17).fill('11')))), undefined)
  assert.deepEqual(readLiveUpdate(JSON.stringify({ ...valid, authorizationRestored: true })), {
    ...valid,
    authorizationRestored: true,
  })
  assert.equal(readLiveUpdate(JSON.stringify({ ...valid, authorizationRestored: 'yes' })), undefined)
  assert.equal(readLiveUpdate('invalid'), undefined)
})

function failingSocket({ visible = () => true } = {}) {
  const states = []
  const timers = []
  const clients = []
  let closeCode = 1006
  const socket = createMemberSocket('3', {
    createClient() {
      const client = {
        configure(options) {
          Object.assign(this, options)
        },
        activate() {
          if (closeCode === undefined) this.onConnect()
          else this.onWebSocketClose({ code: closeCode })
        },
        async deactivate() {},
      }
      clients.push(client)
      return client
    },
    session: async () => ({ id: '3' }),
    csrf: async () => ({ headerName: 'X-CSRF-TOKEN', token: 'test' }),
    socketUrl: () => 'ws://test.invalid/ws',
    random: () => 0.5,
    visible,
    delay(callback, ms) {
      const timer = { callback, ms }
      timers.push(timer)
      return timer
    },
    cancel(timer) {
      if (timer) timer.cancelled = true
    },
  })
  socket.observe((state) => states.push(state))
  const pending = () => timers.filter((timer) => !timer.cancelled && !timer.ran)
  async function runNext() {
    const [timer] = pending()
    timer.ran = true
    timer.callback()
    await tick()
    return timer
  }
  return {
    socket,
    states,
    clients,
    pending,
    runNext,
    succeed() {
      closeCode = undefined
    },
    failWith(code) {
      closeCode = code
    },
  }
}

async function exhaust(harness) {
  harness.socket.start()
  await tick()
  for (let attempt = 0; attempt < 8; attempt++) await harness.runNext()
  assert.equal(harness.states.at(-1), 'offline')
}

test('after eight failed reconnects a visible tab keeps probing every 60 to 90 seconds', async () => {
  const harness = failingSocket()
  try {
    await exhaust(harness)
    assert.deepEqual(
      harness.pending().map(({ ms }) => ms),
      [75_000],
    )
    const before = harness.clients.length
    await harness.runNext()
    assert.equal(harness.clients.length, before + 1, 'probe opens one new connection')
    assert.equal(harness.states.at(-1), 'offline')
    assert.deepEqual(
      harness.pending().map(({ ms }) => ms),
      [75_000],
      'a failed probe schedules the next slow probe',
    )
    harness.succeed()
    await harness.runNext()
    assert.equal(harness.states.at(-1), 'connected')
    assert.equal(harness.pending().length, 0)
  } finally {
    harness.socket.stop()
  }
})

test('hidden tabs postpone the probe and becoming visible retries within two seconds', async () => {
  let visible = false
  const harness = failingSocket({ visible: () => visible })
  try {
    await exhaust(harness)
    const before = harness.clients.length
    await harness.runNext()
    assert.equal(harness.clients.length, before, 'hidden tab does not connect')
    assert.deepEqual(
      harness.pending().map(({ ms }) => ms),
      [75_000],
    )
    visible = true
    harness.succeed()
    harness.socket.retryWhenVisible()
    assert.deepEqual(
      harness.pending().map(({ ms }) => ms),
      [1_000],
      'visible retry replaces the slow probe',
    )
    await harness.runNext()
    assert.equal(harness.states.at(-1), 'connected')
  } finally {
    harness.socket.stop()
  }
})

test('authorization rejection and connection limits never start automatic probes', async () => {
  for (const code of [4401, 4403, 4429]) {
    const harness = failingSocket()
    try {
      harness.failWith(code)
      harness.socket.start()
      await tick()
      assert.equal(harness.pending().length, 0, `close ${code}`)
      harness.socket.retryWhenVisible()
      assert.equal(harness.pending().length, 0, `visible retry after ${code}`)
      // 네트워크 복구(online 이벤트)도 숨은 탭·보이는 탭 모두 자동 재접속하지 않는다. 사용자가 다시 연결을 눌러야 한다.
      harness.socket.retryWhenOnline()
      assert.equal(harness.pending().length, 0, `online retry after ${code}`)
      assert.equal(harness.clients.length, 1, `no new connection after ${code}`)
    } finally {
      harness.socket.stop()
    }
  }
})

test('network recovery still reconnects after the eight automatic attempts are exhausted', async () => {
  const harness = failingSocket()
  try {
    await exhaust(harness)
    harness.socket.retryWhenOnline()
    assert.equal(harness.states.at(-1), 'reconnecting')
    harness.succeed()
    await harness.runNext()
    assert.equal(harness.states.at(-1), 'connected')
  } finally {
    harness.socket.stop()
  }
})

test('stopping the socket cancels a pending offline probe', async () => {
  const harness = failingSocket()
  await exhaust(harness)
  harness.socket.stop()
  assert.equal(harness.pending().length, 0)
})

test('reconnect reconciliation is spread over five to ten seconds and cancelled on stop', async () => {
  assert.equal(reconnectReconcileDelay(0), 5_000)
  assert.equal(reconnectReconcileDelay(0.5), 7_500)
  assert.ok(reconnectReconcileDelay(1) < 10_000)
  assert.ok(reconnectReconcileDelay(-1) >= 5_000)

  const scopes = []
  const client = {
    invalidateQueries({ predicate }) {
      scopes.push(predicate({ queryKey: ['notifications', 'unread'] }))
      return Promise.resolve()
    },
  }
  const refresh = createLiveRefresh(
    client,
    () => true,
    () => true,
  )
  try {
    refresh.reconcileLater(60)
    refresh.reconcileLater(10)
    await wait(30)
    assert.equal(scopes.length, 0, 'second request does not shorten the pending delay')
    await wait(250)
    assert.deepEqual(scopes, [true])
  } finally {
    refresh.stop()
  }

  const stopped = createLiveRefresh(
    client,
    () => true,
    () => true,
  )
  stopped.reconcileLater(20)
  stopped.stop()
  await wait(250)
  assert.equal(scopes.length, 1)
})

test('chat signals refresh only the unread badge and thread lists, and older frames without the field still parse', () => {
  const base = update([], false)
  assert.deepEqual(readLiveUpdate(JSON.stringify({ ...base, chats: true })), { ...base, chats: true })
  assert.deepEqual(readLiveUpdate(JSON.stringify({ ...base, chats: false })), base)
  assert.deepEqual(readLiveUpdate(JSON.stringify(base)), base)
  assert.equal(readLiveUpdate(JSON.stringify({ ...base, chats: 'yes' })), undefined)
})

test('a chat signal invalidates unread and thread queries but not open messages, orders or notifications', async () => {
  const scopes = []
  const keys = [
    ['order-chat', 'unread', '3'],
    ['order-chat', 'threads', '3', '', 0],
    ['order-chat', 'messages', '11', '3'],
    ['order-chat', 'member', '3'],
    ['notifications', 'unread'],
    ['wallet', 'order', '11'],
  ]
  const refresh = createLiveRefresh(
    {
      async invalidateQueries({ predicate }) {
        scopes.push(keys.filter((queryKey) => predicate({ queryKey })))
      },
    },
    () => true,
    () => true,
  )
  try {
    refresh.enqueue({ ...update([]), chats: true })
    await wait(200)
    assert.deepEqual(scopes, [[keys[0], keys[1]]])
    // 주문 신호만 오면 대화 배지는 다시 조회하지 않는다.
    refresh.enqueue(update(['11']))
    await wait(1100)
    assert.deepEqual(scopes[1], [keys[5]])
    // 재접속·화면 복귀 확인은 배지와 목록도 함께 맞춘다.
    refresh.reconcile()
    await wait(1100)
    assert.deepEqual(scopes[2], [keys[0], keys[1], keys[4], keys[5]])
    // 재접속 뒤 지연 재조회도 같은 범위다.
    refresh.reconcileLater(10)
    await wait(1100)
    assert.deepEqual(scopes[3], [keys[0], keys[1], keys[4], keys[5]])
  } finally {
    refresh.stop()
  }
})
