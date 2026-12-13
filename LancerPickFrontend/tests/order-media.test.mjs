import { saveOrderAttempt, readOrderAttempt } from '../src/features/orders/attempt.ts'
import { prepareOrderInput } from '../src/features/orders/validation.ts'
import assert from 'node:assert/strict'
import { test } from 'node:test'
import { uploadPhoto, deletePhoto, photoUrl } from '../src/features/orders/orderMedia.ts'
const id = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
test('사진 경로는 UUID만 허용한다', () => {
  assert.equal(photoUrl(id), '/api/order-media/' + id)
  assert.throws(() => photoUrl('../admin'))
  assert.throws(() => deletePhoto('bad'))
  assert.throws(() => uploadPhoto('../admin', 'REVIEW', new Blob(), 'x.png'))
})
test('납품·후기 업로드와 삭제는 CSRF 헤더를 사용한다', async (t) => {
  const calls = []
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    if (url === '/api/auth/csrf') return Response.json({ headerName: 'X-CSRF-TOKEN', token: 'csrf' })
    calls.push(url)
    assert.equal(init.headers.get('X-CSRF-TOKEN'), 'csrf')
    if (init.method === 'DELETE') return new Response(null, { status: 204 })
    assert.equal(init.method, 'POST')
    assert.equal(init.headers.has('Content-Type'), false)
    assert.equal(init.body.get('file').name, 'x.png')
    return Response.json({ id, size: 1, contentType: 'image/png' }, { status: 201 })
  })
  for (const purpose of ['DELIVERY', 'REVIEW', 'REQUEST']) {
    const photo = await uploadPhoto('42', purpose, new Blob(['x']), 'x.png')
    assert.equal(photo.id, id)
  }
  await deletePhoto(id)
  assert.deepEqual(calls, [
    '/api/orders/42/media?purpose=DELIVERY',
    '/api/orders/42/media?purpose=REVIEW',
    '/api/order-media?purpose=REQUEST&productId=42',
    '/api/order-media/' + id,
  ])
})

test('구매 요청 재확인 시 사진 순서를 유지하고 잘못된 저장값은 거절한다', () => {
  const input = { productId: '42', expectedProductVersion: 0, requirements: '요청', requestKey: id, photoIds: [id] }
  assert.deepEqual(prepareOrderInput(input), input)
  const values = new Map()
  const storage = { getItem: (key) => values.get(key), setItem: (key, value) => values.set(key, value) }
  saveOrderAttempt(storage, '7', input)
  assert.deepEqual(readOrderAttempt(storage, '7', '42'), input)
  assert.throws(() => prepareOrderInput({ ...input, photoIds: [id, id] }))
  assert.throws(() => prepareOrderInput({ ...input, photoIds: ['bad'] }))
})
