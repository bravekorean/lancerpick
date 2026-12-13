import { apiRequest } from '../../shared/api/client.ts'

/** 서버 ProductMediaPolicy와 같은 값. */
export const mediaLimits = {
  imageMaxBytes: 5 * 1024 * 1024,
  attachmentMaxBytes: 20 * 1024 * 1024,
  imagesPerProduct: 10,
  attachmentsPerProduct: 5,
  /** 브라우저에서 줄일 긴 변 길이. 서버 부하 없이 용량을 줄이고 촬영 위치 같은 EXIF도 지운다. */
  imageMaxEdge: 1600,
} as const

/**
 * 판매글 첨부 파일 화면 표시 여부. 2026-12-13 결정으로 화면에서만 숨긴다(사진으로 충분, 내려받기 파일의 위험 대비 이점 작음).
 * 백엔드·DB·API는 그대로라 true로 바꾸면 등록·수정 입력과 상세 목록이 다시 보인다.
 * false인 동안 수정 저장은 attachmentIds를 생략해 기존 첨부를 서버에 그대로 둔다.
 */
export const productAttachmentsEnabled = false

export const attachmentAccept = '.pdf,.zip,.docx,.xlsx,.pptx,.hwp,.hwpx,.txt,.jpg,.jpeg,.png'
export const imageAccept = 'image/jpeg,image/png,image/webp'

export interface ProductAttachment {
  id: string
  name: string
  size: number
  contentType: string
}

export interface UploadedMedia extends ProductAttachment {
  kind: 'IMAGE' | 'ATTACHMENT'
}

const uuid = '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}'
/** 한 줄 전체가 사진 표시줄일 때만 사진으로 본다(서버 ImageTokens와 같은 규칙). 나머지 줄은 글자 그대로 출력한다. */
const imageLine = new RegExp(`^[ \\t]*\\[사진:(${uuid})\\][ \\t]*$`)

export type DescriptionSegment = { kind: 'text'; text: string } | { kind: 'image'; id: string }

export function imageToken(id: string) {
  return `[사진:${id}]`
}

export function parseDescription(text: string): DescriptionSegment[] {
  const segments: DescriptionSegment[] = []
  let buffer: string[] = []
  const flush = () => {
    if (buffer.length && buffer.join('').trim() !== '') segments.push({ kind: 'text', text: buffer.join('\n') })
    buffer = []
  }
  // 오래된 캐시·응답에 본문이 비어 있어도 화면이 깨지지 않게 한다.
  for (const line of (text ?? '').replace(/\r\n?/g, '\n').split('\n')) {
    const match = imageLine.exec(line)
    if (match) {
      flush()
      segments.push({ kind: 'image', id: match[1] })
    } else buffer.push(line)
  }
  flush()
  return segments
}

export function imageIds(text: string) {
  return [...new Set(parseDescription(text).flatMap((segment) => (segment.kind === 'image' ? [segment.id] : [])))]
}

/** 커서 위치에 사진 줄을 넣는다. 앞뒤 줄과 붙지 않도록 줄바꿈을 보탠다. */
export function insertImageToken(text: string, position: number, id: string) {
  const at = Math.max(0, Math.min(position, text.length))
  const before = text.slice(0, at)
  const after = text.slice(at)
  const lead = before === '' || before.endsWith('\n') ? '' : '\n'
  const trail = after.startsWith('\n') ? '' : '\n'
  const inserted = `${lead}${imageToken(id)}${trail}`
  return { text: before + inserted + after, cursor: at + inserted.length }
}

function checkedId(id: string) {
  if (!new RegExp(`^${uuid}$`).test(id)) throw new Error('파일 번호를 확인해 주세요.')
  return id
}

export const mediaUrl = (id: string) => `/api/product-media/${checkedId(id)}`

export function attachmentUrl(productId: string, id: string) {
  if (!/^[0-9]{1,19}$/.test(productId)) throw new Error('상품 번호를 확인해 주세요.')
  return `/api/products/${productId}/attachments/${checkedId(id)}`
}

export function formatBytes(size: number) {
  if (size < 1024) return `${size}B`
  if (size < 1024 * 1024) return `${Math.round(size / 1024)}KB`
  return `${(size / 1024 / 1024).toFixed(1)}MB`
}

/** 업로드는 자동 재전송하지 않는다. 실패하면 사용자가 다시 고른다. */
export function uploadProductMedia(file: Blob, name: string, kind: UploadedMedia['kind']) {
  const form = new FormData()
  form.append('kind', kind)
  form.append('file', file, name)
  return apiRequest<UploadedMedia>('/product-media', { method: 'POST', formData: form })
}

export function checkAttachment(file: File) {
  const extension = file.name.split('.').pop()?.toLowerCase() ?? ''
  if (!attachmentAccept.split(',').includes(`.${extension}`))
    throw new Error('PDF, ZIP, docx·xlsx·pptx, hwp·hwpx, TXT, JPG, PNG 파일만 첨부할 수 있어요.')
  if (file.size < 1) throw new Error('빈 파일은 첨부할 수 없어요.')
  if (file.size > mediaLimits.attachmentMaxBytes) throw new Error('첨부 파일은 하나에 20MB 이하만 올릴 수 있어요.')
}

/**
 * 사진을 브라우저에서 긴 변 1600px 이하로 줄여 WebP(지원하지 않으면 JPEG)로 다시 만든다. 서버는 다시 인코딩하지 않으므로 CPU를 쓰지 않고,
 * 원본의 EXIF(촬영 위치 등)도 이 과정에서 빠진다.
 */
export async function prepareImage(file: File): Promise<{ blob: Blob; name: string }> {
  if (!imageAccept.split(',').includes(file.type)) throw new Error('JPEG, PNG, WebP 사진만 올릴 수 있어요.')
  const bitmap = await createImageBitmap(file, { imageOrientation: 'from-image' }).catch(() => {
    throw new Error('사진을 읽지 못했어요. 다른 사진을 골라 주세요.')
  })
  const scale = Math.min(1, mediaLimits.imageMaxEdge / Math.max(bitmap.width, bitmap.height))
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(1, Math.round(bitmap.width * scale))
  canvas.height = Math.max(1, Math.round(bitmap.height * scale))
  const context = canvas.getContext('2d')
  if (!context) throw new Error('이 브라우저에서는 사진을 준비하지 못했어요.')
  context.drawImage(bitmap, 0, 0, canvas.width, canvas.height)
  bitmap.close()
  const encode = (type: string) => new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, type, 0.85))
  let blob = await encode('image/webp')
  let extension = 'webp'
  if (!blob || blob.type !== 'image/webp') {
    // JPEG는 투명도를 지원하지 않아 흰 배경을 깐다.
    context.globalCompositeOperation = 'destination-over'
    context.fillStyle = '#fff'
    context.fillRect(0, 0, canvas.width, canvas.height)
    blob = await encode('image/jpeg')
    extension = 'jpg'
  }
  if (!blob) throw new Error('사진을 준비하지 못했어요. 다른 사진을 골라 주세요.')
  if (blob.size > mediaLimits.imageMaxBytes) throw new Error('사진 용량이 너무 커요. 다른 사진을 골라 주세요.')
  const base = file.name.replace(/\.[^.]*$/, '') || 'image'
  return { blob, name: `${base}.${extension}` }
}
