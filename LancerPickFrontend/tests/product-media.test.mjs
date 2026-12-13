import assert from 'node:assert/strict'
import { after, test } from 'node:test'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter, Routes, Route } from 'react-router'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createServer } from 'vite'

const server = await createServer({
  configFile: false,
  cacheDir: 'node_modules/.vite-test-product-media',
  server: { middlewareMode: true, ws: false, watch: null },
  appType: 'custom',
})
const media = await server.ssrLoadModule('/src/features/products/media.ts')
const { ProductDescription } = await server.ssrLoadModule('/src/features/products/components/ProductDescription.tsx')
const { ProductDetailPage } = await server.ssrLoadModule('/src/features/products/pages/ProductDetailPage.tsx')
const management = await server.ssrLoadModule('/src/features/products/management.ts')
after(() => server.close())

const a = '0f8fad5b-d9cb-469f-a165-70867728950e'
const b = '7c9e6679-7425-40de-944b-e07fc1f90ae7'

test('only whole-line tokens become images, same rule as the server', () => {
  const text = `소개\n[사진:${a}]\n  [사진:${b}]  \n문장 중간 [사진:${a}] 은 글자\n[사진:${a.toUpperCase()}]`
  assert.deepEqual(media.imageIds(text), [a, b])
  const segments = media.parseDescription(text)
  assert.deepEqual(
    segments.map((segment) => segment.kind),
    ['text', 'image', 'image', 'text'],
  )
})

test('image token is inserted on its own line at the cursor', () => {
  assert.equal(media.insertImageToken('앞뒤', 1, a).text, `앞\n[사진:${a}]\n뒤`)
  assert.equal(media.insertImageToken('', 0, a).text, `[사진:${a}]\n`)
  assert.equal(media.insertImageToken('첫 줄\n', 4, a).text, `첫 줄\n[사진:${a}]\n`)
})

test('description renders text escaped and images through the permission-checked API only', () => {
  const html = renderToStaticMarkup(
    createElement(ProductDescription, {
      text: `<img src=x onerror=alert(1)>\n[사진:${a}]\n<script>alert(2)</script>`,
    }),
  )
  assert.match(html, /&lt;img src=x onerror=alert\(1\)&gt;/)
  assert.match(html, /&lt;script&gt;/)
  assert.doesNotMatch(html, /<script>|<img src=x/)
  assert.match(html, new RegExp(`<img src="/api/product-media/${a}"[^>]*loading="lazy"`))
  assert.match(html, /rel="noopener noreferrer"/)
})

test('urls reject anything but server ids', () => {
  assert.throws(() => media.mediaUrl('../../admin'))
  assert.throws(() => media.attachmentUrl('1/../2', a))
  assert.equal(media.attachmentUrl('12', a), `/api/products/12/attachments/${a}`)
})

test('detail page shows inline photo and attachments only when enabled', () => {
  const id = '42'
  const client = new QueryClient()
  client.setQueryData(['products', 'detail', id], {
    id,
    title: '사진 상품',
    priceAmount: 50000,
    durationDays: 3,
    category: { id: '1', name: '디자인', displayOrder: 0 },
    seller: { id: '2', displayName: '판매자' },
    description: `소개\n[사진:${a}]\n마무리`,
    scopeDescription: '범위',
    preparationDescription: '준비',
    version: 1,
    saleStatus: 'ON_SALE',
    createdAt: '2026-12-12T00:00:00Z',
    updatedAt: '2026-12-12T00:00:00Z',
    minimumOrderAmount: null,
    attachments: [{ id: b, name: '견적서 <최종>.pdf', size: 2_400_000, contentType: 'application/pdf' }],
  })
  try {
    const html = renderToStaticMarkup(
      createElement(
        MemoryRouter,
        { initialEntries: [`/products/${id}`] },
        createElement(
          QueryClientProvider,
          { client },
          createElement(
            Routes,
            null,
            createElement(Route, { path: '/products/:id', element: createElement(ProductDetailPage) }),
          ),
        ),
      ),
    )
    assert.match(html, new RegExp(`/api/product-media/${a}`))
    if (media.productAttachmentsEnabled) {
      assert.match(html, /첨부 파일/)
      assert.match(html, new RegExp(`href="/api/products/42/attachments/${b}"`))
      assert.match(html, /견적서 &lt;최종&gt;\.pdf/)
      assert.match(html, /2\.3MB/)
    } else {
      // 첨부 화면을 숨긴 동안은 서버가 첨부를 내려줘도 목록을 그리지 않는다.
      assert.doesNotMatch(html, /첨부 파일/)
      assert.doesNotMatch(html, /\/attachments\//)
      assert.doesNotMatch(html, /견적서/)
    }
  } finally {
    client.clear()
  }
})

test('attachment ids are bounded before sending', () => {
  assert.throws(() => management.patchProduct('1', {}, 0, [a, a]))
  assert.throws(() => management.patchProduct('1', {}, 0, ['1', '2', '3', '4', '5', '6']))
})
