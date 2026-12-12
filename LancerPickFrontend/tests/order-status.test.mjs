import assert from 'node:assert/strict'
import { test } from 'node:test'
import {
  cancellationStatusLabel,
  isClosedOrderStatus,
  orderStatusLabel,
  orderStatusTones,
  orderStatuses,
  visibleCommandMessage,
  visibleCurrentDueAt,
} from '../src/features/orders/status.ts'
import { toneOf } from '../src/shared/lib/statusTone.ts'

test('order list and detail share a Korean label for every known status', () => {
  assert.equal(orderStatuses.length, 8)
  for (const status of orderStatuses) assert.notEqual(orderStatusLabel(status), status)
  assert.equal(orderStatusLabel('UNKNOWN'), 'UNKNOWN')
})

test('cancellation request states use understandable labels', () => {
  assert.equal(cancellationStatusLabel('PENDING'), '처리 대기')
  assert.equal(cancellationStatusLabel('APPROVED'), '승인됨')
  assert.equal(cancellationStatusLabel('REJECTED'), '거절됨')
  assert.equal(cancellationStatusLabel('WITHDRAWN'), '철회됨')
  assert.equal(cancellationStatusLabel('UNKNOWN'), 'UNKNOWN')
})

test('주문 상태 배지는 구매 확정만 완료 색이고 거절·취소·종료와 진행 상태는 기본 색이다', () => {
  assert.equal(toneOf(orderStatusTones, 'COMPLETED'), 'ok')
  for (const status of [
    'REJECTED',
    'CANCELLED',
    'TERMINATED',
    'REQUESTED',
    'IN_PROGRESS',
    'AWAITING_CONTRACT',
    'NEW_STATUS',
  ])
    assert.equal(toneOf(orderStatusTones, status), 'neutral', status)
})

test('command result notice disappears once live refresh moves the order to another status', () => {
  const message = { status: 'AWAITING_CONFIRMATION', text: '주문 상태가 납품 확인 대기(으)로 확인됐어요.' }
  assert.equal(visibleCommandMessage(message, 'AWAITING_CONFIRMATION'), message.text)
  assert.equal(visibleCommandMessage(message, 'COMPLETED'), '')
  assert.equal(visibleCommandMessage(null, 'COMPLETED'), '')
})

test('closed orders hide the current due date while active orders keep it', () => {
  const dueAt = '2027-01-11T17:48:00Z'
  for (const status of ['COMPLETED', 'REJECTED', 'CANCELLED', 'TERMINATED']) {
    assert.equal(isClosedOrderStatus(status), true)
    assert.equal(visibleCurrentDueAt({ status, currentDueAt: dueAt }), null)
  }
  for (const status of ['IN_PROGRESS', 'AWAITING_CONFIRMATION', 'REVISION_IN_PROGRESS', 'AWAITING_BALANCE']) {
    assert.equal(isClosedOrderStatus(status), false)
    assert.equal(visibleCurrentDueAt({ status, currentDueAt: dueAt }), dueAt)
  }
})
