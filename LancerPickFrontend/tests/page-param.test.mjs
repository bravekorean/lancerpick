import assert from 'node:assert/strict'
import { test } from 'node:test'
import { MAX_PAGE, parsePageParam } from '../src/shared/lib/pageParam.ts'
import { readSettlementFilters } from '../src/features/settlements/filters.ts'
import { readOrderListFilters } from '../src/features/orders/listFilters.ts'

test('URL page 값은 0 이상 int 범위 정수만 그대로 읽고 나머지는 첫 페이지다', () => {
  assert.equal(parsePageParam(null), 0)
  assert.equal(parsePageParam('3'), 3)
  assert.equal(parsePageParam(String(MAX_PAGE)), MAX_PAGE)
  for (const raw of ['-1', '1.5', 'abc', String(MAX_PAGE + 1), 'Infinity', 'NaN']) {
    assert.equal(parsePageParam(raw), 0, raw)
  }
  // 기존 Number() 변환 규칙을 그대로 따른다: 빈 문자열·공백은 0, 지수 표기는 정수 값.
  assert.equal(parsePageParam(''), 0)
  assert.equal(parsePageParam(' 2 '), 2)
  assert.equal(parsePageParam('1e2'), 100)
})

test('주문·정산 목록 필터가 같은 page 규칙을 쓴다', () => {
  for (const [raw, expected] of [
    ['2', 2],
    ['-1', 0],
    ['2147483648', 0],
    ['0.5', 0],
  ]) {
    const params = new URLSearchParams({ page: raw })
    assert.equal(readSettlementFilters(params).page, expected, raw)
    assert.equal(readOrderListFilters(params).page, expected, raw)
  }
})
