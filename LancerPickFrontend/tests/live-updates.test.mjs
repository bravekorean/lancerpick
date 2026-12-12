import assert from 'node:assert/strict'
import { test } from 'node:test'
import { createLiveRefresh, readLiveUpdate } from '../src/features/live-updates/refresh.ts'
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
  assert.equal(readLiveUpdate('invalid'), undefined)
})
