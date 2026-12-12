import assert from 'node:assert/strict'
import { test } from 'node:test'
import { readToSend, retryableReadFailure, shouldSendRead } from '../src/features/order-chat/unread.ts'
import { ApiError } from '../src/shared/api/client.ts'
import { chatEnterAction } from '../src/features/order-chat/keyboard.ts'

test('read position is sent only when the displayed sequence moves forward', () => {
  assert.equal(shouldSendRead('3', undefined), true)
  assert.equal(shouldSendRead('3', '2'), true)
  assert.equal(shouldSendRead('3', '3'), false)
  assert.equal(shouldSendRead('2', '3'), false)
  assert.equal(shouldSendRead('10', '9'), true, 'compares numerically, not as text')
  assert.equal(shouldSendRead('9223372036854775807', '9223372036854775806'), true)
  assert.equal(shouldSendRead('0', undefined), false)
  assert.equal(shouldSendRead('-1', undefined), false)
  assert.equal(shouldSendRead('abc', undefined), false)
  assert.equal(shouldSendRead(undefined, undefined), false)
})
test('own last message is sent once per room so rows missing on the server can be recovered', () => {
  assert.equal(readToSend('5', true, undefined), true, 'first view of a room sends even when the last message is mine')
  assert.equal(readToSend('6', true, '5'), false, 'later own messages are already read by the send transaction')
  assert.equal(readToSend('6', false, '5'), true)
  assert.equal(readToSend('5', false, '5'), false)
})

test('only network failures and 5xx retry the same read position', () => {
  const error = (status) => new ApiError(status, { code: 'X', message: 'x', fieldErrors: [] })
  assert.equal(retryableReadFailure(new TypeError('Failed to fetch')), true)
  assert.equal(retryableReadFailure(error(503)), true)
  for (const status of [400, 401, 403, 404]) assert.equal(retryableReadFailure(error(status)), false)
  assert.equal(retryableReadFailure(new DOMException('aborted', 'AbortError')), false)
})

test('Enter sends, Alt+Enter inserts a newline, IME and held Enter never send', () => {
  const key = { key: 'Enter', altKey: false, isComposing: false, keyCode: 13, repeat: false }
  assert.equal(chatEnterAction(key), 'send')
  assert.equal(chatEnterAction({ ...key, altKey: true }), 'newline')
  assert.equal(chatEnterAction({ ...key, isComposing: true }), 'ignore')
  assert.equal(chatEnterAction({ ...key, keyCode: 229 }), 'ignore')
  assert.equal(chatEnterAction({ ...key, repeat: true }), 'ignore')
})
