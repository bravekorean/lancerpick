import { apiRequest } from '../../shared/api/client.ts'
export const photoLimits = { REQUEST: 5, DELIVERY: 10, REVIEW: 5 } as const
export type Purpose = keyof typeof photoLimits
export function isPhotoId(id: unknown): id is string {
  return typeof id === 'string' && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(id)
}
function path(id: string) {
  if (!isPhotoId(id)) throw new Error('사진 번호를 확인해 주세요.')
  return '/order-media/' + id
}
export const photoUrl = (id: string) => '/api' + path(id)
export const deletePhoto = (id: string) => apiRequest<void>(path(id), { method: 'DELETE' })
export function uploadPhoto(targetId: string, purpose: Purpose, file: Blob, name: string) {
  if (!/^[1-9][0-9]{0,18}$/.test(targetId)) throw new Error('주문 또는 상품 번호를 확인해 주세요.')
  const formData = new FormData()
  formData.append('file', file, name)
  return apiRequest<{ id: string; size: number; contentType: string }>(
    purpose === 'REQUEST'
      ? '/order-media?purpose=REQUEST&productId=' + targetId
      : '/orders/' + targetId + '/media?purpose=' + purpose,
    { method: 'POST', formData },
  )
}
