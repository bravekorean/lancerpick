// API 명세에 맞춘 요청·응답 타입을 구현할 때 정의합니다.
export interface Category {
  id: string
  name: string
  displayOrder: number
}
export interface ProductSummary {
  id: string
  title: string
  priceAmount: number
  durationDays: number
  category: Category
  seller: { id: string; displayName: string }
  /** 목록 카드 썸네일 사진 ID. 사진이 없으면 null(본인 목록 응답에는 없을 수 있음). */
  thumbnailMediaId?: string | null
}
export interface ProductSearch {
  keyword: string
  categoryId: string
  page: number
  size: number
  minPrice?: string
  maxPrice?: string
  maxDurationDays?: string
  sort?: string
  sellerId?: string
}
export interface OwnedProductSummary extends ProductSummary {
  saleStatus: 'ON_SALE' | 'STOPPED'
  isHidden: boolean
  version: number
  createdAt: string
  updatedAt: string
}
export interface ProductDetail extends ProductSummary {
  minimumOrderAmount: number | null
  attachments: import('./media.ts').ProductAttachment[]
  description: string
  scopeDescription: string
  preparationDescription: string
  version: number
  saleStatus: 'ON_SALE'
  createdAt: string
  updatedAt: string
}
