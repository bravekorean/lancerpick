import { useQuery } from '@tanstack/react-query'
import { ApiError, apiRequest } from '../../shared/api/client.ts'
import { isUnclearResult } from '../auth/session.ts'
import { codePointLength, normalizeText } from '../../shared/lib/text.ts'
import { isValidProductId as isValidId } from './validation.ts'

/** 관리자 카테고리 관리. 서버 응답의 id는 문자열이고, productCount가 0일 때만 삭제할 수 있다. */
export interface AdminCategory {
  id: string
  name: string
  displayOrder: number
  productCount: number
}

export interface CategoryInput {
  name: string
  displayOrder: number
}

export const CATEGORY_NAME_MAX = 50
export const DISPLAY_ORDER_MAX = 9999

/** 서버(AdminCategoryService)와 같은 기준: 앞뒤 공백 정리 후 1~50자, 줄바꿈·제어 문자 불가, 순서 0~9999 정수. */
export function validateCategory(name: string, displayOrder: string): { input?: CategoryInput; error?: string } {
  const normalized = normalizeText(name)
  const length = codePointLength(normalized)
  if (length < 1) return { error: '카테고리 이름을 입력해 주세요.' }
  if (length > CATEGORY_NAME_MAX) return { error: `카테고리 이름은 ${CATEGORY_NAME_MAX}자까지 입력할 수 있어요.` }
  // eslint-disable-next-line no-control-regex
  if (/[\u0000-\u001f\u007f-\u009f]/.test(normalized)) return { error: '이름에는 줄바꿈을 넣을 수 없어요.' }
  if (!/^[0-9]{1,4}$/.test(displayOrder))
    return { error: `표시 순서는 0~${DISPLAY_ORDER_MAX} 사이 숫자로 입력해 주세요.` }
  return { input: { name: normalized, displayOrder: Number(displayOrder) } }
}

/**
 * 목록을 다시 불러와야 하는 실패의 페이지 안내 문구. undefined면 행·폼 안의 오류로 보여 준다(입력 오류·이름 중복 등).
 */
export function pageNoticeFor(failure: unknown): string | undefined {
  if (isUnclearResult(failure))
    return '처리 결과를 확인하지 못해 목록을 다시 불러왔어요. 반영됐는지 확인한 뒤 필요하면 다시 시도해 주세요.'
  if (failure instanceof ApiError && failure.status === 404)
    return '이미 삭제된 카테고리예요. 최신 목록을 다시 불러왔어요.'
  if (failure instanceof ApiError && failure.code === 'CATEGORY_IN_USE')
    return `${failure.message} 최신 상품 수를 다시 불러왔어요.`
  return undefined
}

/** 새 카테고리의 기본 순서: 지금 가장 큰 순서 + 1(최대값을 넘지 않게). */
export function nextDisplayOrder(categories: readonly AdminCategory[]) {
  const max = categories.reduce((value, item) => Math.max(value, item.displayOrder), -1)
  return Math.min(max + 1, DISPLAY_ORDER_MAX)
}

export function getAdminCategories(signal?: AbortSignal) {
  return apiRequest<AdminCategory[]>('/admin/categories', { signal })
}

/** 등록·수정·삭제는 공통 apiRequest가 CSRF를 붙이며 실패해도 자동으로 다시 보내지 않는다. */
export function createCategory(input: CategoryInput, isCurrentAccount?: () => boolean) {
  return apiRequest<AdminCategory>('/admin/categories', {
    method: 'POST',
    isCurrentAccount,
    json: { name: input.name, displayOrder: input.displayOrder },
  })
}

export function updateCategory(id: string, input: CategoryInput, isCurrentAccount?: () => boolean) {
  if (!isValidId(id)) return Promise.reject(new Error('올바른 카테고리 번호가 아니에요.'))
  return apiRequest<AdminCategory>(`/admin/categories/${id}`, {
    method: 'PATCH',
    isCurrentAccount,
    json: { name: input.name, displayOrder: input.displayOrder },
  })
}

export function deleteCategory(id: string, isCurrentAccount?: () => boolean) {
  if (!isValidId(id)) return Promise.reject(new Error('올바른 카테고리 번호가 아니에요.'))
  return apiRequest<undefined>(`/admin/categories/${id}`, { method: 'DELETE', isCurrentAccount })
}

/**
 * 관리자 조회 캐시는 ['admin'] 아래에 둬 계정 전환 때 지워진다. 다른 관리자가 바꿀 수 있어 매번 최신으로 조회한다.
 * 저장 뒤에는 공개 목록·상품 등록 화면이 쓰는 ['categories']도 함께 무효화한다.
 */
export const categoryKeys = { admin: ['admin', 'categories'] as const, public: ['categories'] as const }

export const useAdminCategories = () =>
  useQuery({
    queryKey: categoryKeys.admin,
    queryFn: ({ signal }) => getAdminCategories(signal),
    retry: false,
    staleTime: 0,
    gcTime: 0,
  })
