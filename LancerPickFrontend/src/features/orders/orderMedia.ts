import { apiRequest } from '../../shared/api/client.ts'
export const photoLimits = { DELIVERY: 10, REVIEW: 5 } as const
export type Purpose = keyof typeof photoLimits
function path(id: string) {
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(id))
    throw new Error('사진 번호를 확인해 주세요.')
  return '/order-media/' + id
}
export const photoUrl = (id: string) => '/api' + path(id)
export const deletePhoto = (id: string) => apiRequest<void>(path(id), { method: 'DELETE' })
export function uploadPhoto(orderId: string, purpose: Purpose, file: Blob, name: string) {
  if (!/^[1-9][0-9]{0,18}$/.test(orderId)) throw new Error('주문 번호를 확인해 주세요.')
  const formData = new FormData()
  formData.append('file', file, name)
  return apiRequest<{ id: string; size: number; contentType: string }>(
    '/orders/' + orderId + '/media?purpose=' + purpose,
    { method: 'POST', formData },
  )
}
