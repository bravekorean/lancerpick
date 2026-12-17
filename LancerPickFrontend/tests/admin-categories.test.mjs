import assert from 'node:assert/strict'
import { after, afterEach, test } from 'node:test'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createServer } from 'vite'
import {
  createCategory,
  deleteCategory,
  getAdminCategories,
  nextDisplayOrder,
  pageNoticeFor,
  updateCategory,
  validateCategory,
} from '../src/features/admin/categoryApi.ts'
import { ApiError, clearCsrfToken } from '../src/shared/api/client.ts'

const server = await createServer({
  configFile: false,
  cacheDir: 'node_modules/.vite-test-admin-categories',
  server: { middlewareMode: true, ws: false, watch: null },
  appType: 'custom',
})
const { AdminCategoryPage } = await server.ssrLoadModule('/src/features/admin/pages/AdminCategoryPage.tsx')
after(async () => {
  await server.close()
})

const original = globalThis.fetch
afterEach(() => {
  globalThis.fetch = original
  clearCsrfToken()
})
const json = (value, status = 200) =>
  new Response(JSON.stringify(value), { status, headers: { 'Content-Type': 'application/json' } })

/** CSRF 토큰 요청에 답하고 나머지 요청은 [url, method, body]로 기록한다. */
function recordRequests(reply) {
  const sent = []
  globalThis.fetch = async (url, options) => {
    if (url === '/api/auth/csrf') return json({ headerName: 'X-XSRF-TOKEN', token: 't' })
    sent.push([url, options.method, options.body])
    return reply(url, options)
  }
  return sent
}

test('requests use the documented admin category endpoints and bodies', async () => {
  const sent = recordRequests((url, options) =>
    options.method === 'DELETE' ? new Response(null, { status: 204 }) : json({ id: '8' }),
  )
  await getAdminCategories()
  await createCategory({ name: '사진', displayOrder: 7 })
  await updateCategory('9007199254740993', { name: '음악', displayOrder: 8 })
  await deleteCategory('8')
  assert.deepEqual(sent, [
    ['/api/admin/categories', 'GET', undefined],
    ['/api/admin/categories', 'POST', '{"name":"사진","displayOrder":7}'],
    ['/api/admin/categories/9007199254740993', 'PATCH', '{"name":"음악","displayOrder":8}'],
    ['/api/admin/categories/8', 'DELETE', undefined],
  ])
})

test('invalid ids are rejected before any request', async () => {
  const sent = recordRequests(() => json({}))
  await assert.rejects(updateCategory('0', { name: 'x', displayOrder: 1 }))
  await assert.rejects(deleteCategory('abc'))
  assert.deepEqual(sent, [])
})

test('validation matches the server: trimmed 1~50 chars, no line breaks, order 0~9999', () => {
  assert.deepEqual(validateCategory('  사진  ', '7'), { input: { name: '사진', displayOrder: 7 } })
  assert.ok(validateCategory('   ', '1').error)
  assert.ok(validateCategory('줄\n바꿈', '1').error)
  assert.ok(validateCategory('가'.repeat(51), '1').error)
  assert.deepEqual(validateCategory('😀'.repeat(50), '0').input?.displayOrder, 0)
  assert.ok(validateCategory('사진', '').error)
  assert.ok(validateCategory('사진', '10000').error)
  assert.ok(validateCategory('사진', '-1').error)
})

test('next display order follows the largest one and stays within the maximum', () => {
  assert.equal(nextDisplayOrder([]), 0)
  assert.equal(
    nextDisplayOrder([
      { id: '1', name: 'a', displayOrder: 3, productCount: 0 },
      { id: '2', name: 'b', displayOrder: 6, productCount: 1 },
    ]),
    7,
  )
  assert.equal(nextDisplayOrder([{ id: '1', name: 'a', displayOrder: 9999, productCount: 0 }]), 9999)
})

test('page lists categories with product counts and disables delete while products remain', () => {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  client.setQueryData(
    ['admin', 'categories'],
    [
      { id: '1', name: '디자인', displayOrder: 1, productCount: 12 },
      { id: '8', name: '사진', displayOrder: 7, productCount: 0 },
    ],
  )
  const html = renderToStaticMarkup(
    createElement(
      QueryClientProvider,
      { client },
      createElement(MemoryRouter, { initialEntries: ['/admin/categories'] }, createElement(AdminCategoryPage)),
    ),
  )
  assert.match(html, /<h1>카테고리 관리<\/h1>/)
  assert.match(
    html,
    /href="\/admin\/categories"[^>]*aria-current="page"|aria-current="page"[^>]*href="\/admin\/categories"/,
  )
  assert.match(html, /총 2개/)
  assert.match(html, /12개/)
  assert.equal(html.match(/상품이 있어 삭제할 수 없어요/g)?.length, 1)
  assert.equal(html.match(/<button[^>]*disabled=""[^>]*>삭제<\/button>/g)?.length, 1)
  // 새 카테고리 순서 기본값은 가장 큰 순서 다음이다.
  assert.match(html, /inputMode="numeric" value="8"|value="8"[^>]*inputMode="numeric"/i)
})

test('failures that refresh the list are shown as a page notice, input errors stay on the row', () => {
  const error = (status, code, message = '안내') => new ApiError(status, { code, message, fieldErrors: [] })
  // 결과 불명확(연결 끊김·5xx·형식 오류)·없는 카테고리·상품이 생긴 카테고리는 목록을 다시 불러오며 페이지에 남긴다.
  assert.match(pageNoticeFor(error(0, 'NETWORK_ERROR')), /처리 결과를 확인하지 못해/)
  assert.match(pageNoticeFor(error(503, 'HTTP_ERROR')), /처리 결과를 확인하지 못해/)
  assert.match(pageNoticeFor(new Error('x')), /처리 결과를 확인하지 못해/)
  assert.match(pageNoticeFor(error(404, 'RESOURCE_NOT_FOUND')), /이미 삭제된 카테고리/)
  assert.match(pageNoticeFor(error(409, 'CATEGORY_IN_USE', '상품이 있어요.')), /^상품이 있어요\. 최신 상품 수/)
  // 입력 오류·이름 중복은 그 행(폼)에 보여 준다.
  assert.equal(pageNoticeFor(error(409, 'CATEGORY_NAME_DUPLICATE')), undefined)
  assert.equal(pageNoticeFor(error(400, 'VALIDATION_FAILED')), undefined)
})
