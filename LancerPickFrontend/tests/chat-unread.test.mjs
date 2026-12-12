import assert from 'node:assert/strict'
import { test } from 'node:test'
import { shouldSendRead } from '../src/features/order-chat/unread.ts'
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
test('Enter sends, Alt+Enter inserts a newline, IME and held Enter never send', () => {
  const key = { key: 'Enter', altKey: false, isComposing: false, keyCode: 13, repeat: false }
  assert.equal(chatEnterAction(key), 'send')
  assert.equal(chatEnterAction({ ...key, altKey: true }), 'newline')
  assert.equal(chatEnterAction({ ...key, isComposing: true }), 'ignore')
  assert.equal(chatEnterAction({ ...key, keyCode: 229 }), 'ignore')
  assert.equal(chatEnterAction({ ...key, repeat: true }), 'ignore')
})
