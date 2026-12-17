import { useRef, useState, type FormEvent } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { ApiError } from '../../../shared/api/client'
import { AsyncState } from '../../../shared/components/AsyncState'
import { useMountedRef } from '../../../shared/lib/useMountedRef'
import { captureAccountScope } from '../../auth/session'
import { accessProblem } from '../access'
import {
  CATEGORY_NAME_MAX,
  DISPLAY_ORDER_MAX,
  categoryKeys,
  createCategory,
  deleteCategory,
  nextDisplayOrder,
  pageNoticeFor,
  updateCategory,
  useAdminCategories,
  validateCategory,
  type AdminCategory,
} from '../categoryApi'
import { AdminAccessNotice } from './AdminAccess'
import { AdminNav } from './AdminNav'
import styles from './Admin.module.css'

/**
 * /admin/categories. 카테고리 등록·이름/순서 수정·삭제. 숨김(비활성) 기능은 없다.
 * 삭제는 상품이 하나도 없을 때만 가능하다(숨김·판매 중지 상품 포함). 서버가 최종 판단하며 409면 안내만 한다.
 * 결과가 불명확하거나 목록이 바뀌는 실패(연결 끊김·5xx, 404, CATEGORY_IN_USE)는 목록을 다시 불러오는데, 그때 수정된 행은
 * key가 바뀌어 새로 그려지고 삭제된 행은 사라진다. 그래서 그 안내는 행이 아니라 이 페이지 상태(notice)에 둔다.
 */
export function AdminCategoryPage() {
  const list = useAdminCategories()
  const problem = accessProblem(list.error)
  const [notice, setNotice] = useState<string>()
  return (
    <section className={styles.page}>
      <p className={styles.eyebrow}>ADMIN</p>
      <AdminNav />
      <h1>카테고리 관리</h1>
      <p className={styles.lead}>
        공개 목록과 상품 등록 화면에 보이는 카테고리를 관리해요. 이름을 바꾸면 이미 등록된 상품과 주문 화면의 이름도
        함께 바뀌어요. 상품이 남아 있는 카테고리는 삭제할 수 없어요.
      </p>
      {problem ? (
        <AdminAccessNotice problem={problem} />
      ) : list.isError ? (
        <AsyncState
          title="카테고리를 불러오지 못했어요"
          error={list.error}
          onRetry={() => {
            void list.refetch()
          }}
        />
      ) : !list.data ? (
        <AsyncState title="카테고리를 불러오는 중이에요" />
      ) : (
        <>
          <CreateForm suggestedOrder={nextDisplayOrder(list.data)} onNotice={setNotice} />
          {notice && (
            <div className={styles.notice} role="status">
              <p>{notice}</p>
              <button
                className={`${styles.button} ${styles.secondary}`}
                type="button"
                onClick={() => setNotice(undefined)}
              >
                확인
              </button>
            </div>
          )}
          <p className={styles.count}>총 {list.data.length}개</p>
          {list.data.length === 0 ? (
            <p className={styles.empty}>등록된 카테고리가 없어요.</p>
          ) : (
            <div className={styles.tableWrap}>
              <table className={styles.table}>
                <thead>
                  <tr>
                    <th scope="col">번호</th>
                    <th scope="col">표시 순서</th>
                    <th scope="col">이름</th>
                    <th scope="col">상품 수</th>
                    <th scope="col">관리</th>
                  </tr>
                </thead>
                <tbody>
                  {list.data.map((category) => (
                    <CategoryRow
                      key={`${category.id}:${category.name}:${category.displayOrder}`}
                      category={category}
                      onNotice={setNotice}
                    />
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
    </section>
  )
}

type Notify = (message: string | undefined) => void

/** 등록·수정·삭제 공통: 계정 경계 확인, 빠른 두 번 클릭 방지, 성공·목록이 바뀌는 실패 뒤 목록 새로고침. */
function useCategoryCommand<T>(
  send: (input: T, scope: () => boolean) => Promise<unknown>,
  onNotice: Notify,
  onDone?: () => void,
) {
  const client = useQueryClient()
  const active = useMountedRef()
  const sending = useRef(false)
  const [error, setError] = useState<string>()
  const refresh = () =>
    Promise.all([
      client.invalidateQueries({ queryKey: categoryKeys.admin }),
      client.invalidateQueries({ queryKey: categoryKeys.public }),
    ])
  const mutation = useMutation({
    retry: false,
    mutationFn: ({ input, scope }: { input: T; scope: () => boolean }) => send(input, scope),
    onSettled: () => {
      sending.current = false
    },
    onSuccess: async (_result, { scope }) => {
      // 기다리는 동안 계정이 바뀌었으면 이전 계정의 결과를 화면·캐시에 반영하지 않는다.
      if (!scope()) return
      if (active.current) onDone?.()
      await refresh()
    },
    onError: async (failure, { scope }) => {
      if (!scope()) return
      const notice = pageNoticeFor(failure)
      if (notice) {
        // 페이지 상태라 이 행이 새로고침으로 다시 그려지거나 사라져도 남는다.
        onNotice(notice)
        await refresh()
        return
      }
      if (active.current)
        setError(failure instanceof ApiError ? failure.message : '처리하지 못했어요. 다시 시도해 주세요.')
    },
  })
  function run(input: T) {
    if (mutation.isPending || sending.current) return
    sending.current = true
    setError(undefined)
    onNotice(undefined)
    mutation.mutate({ input, scope: captureAccountScope(client) })
  }
  return { run, error, setError, pending: mutation.isPending, problem: accessProblem(mutation.error) }
}

function CreateForm({ suggestedOrder, onNotice }: { suggestedOrder: number; onNotice: Notify }) {
  const [name, setName] = useState('')
  const [order, setOrder] = useState(String(suggestedOrder))
  const [done, setDone] = useState<string>()
  const sent = useRef({ name: '', displayOrder: 0 })
  const command = useCategoryCommand(
    (input: { name: string; displayOrder: number }, scope) => createCategory(input, scope),
    onNotice,
    () => {
      // 이어서 추가하기 쉽게 이름은 비우고 순서는 방금 값 다음으로 둔다.
      setDone(`'${sent.current.name}' 카테고리를 추가했어요.`)
      setName('')
      setOrder(String(Math.min(sent.current.displayOrder + 1, DISPLAY_ORDER_MAX)))
    },
  )
  if (command.problem) return <AdminAccessNotice problem={command.problem} />

  function submit(event: FormEvent) {
    event.preventDefault()
    setDone(undefined)
    const result = validateCategory(name, order)
    if (!result.input) {
      command.setError(result.error)
      return
    }
    sent.current = result.input
    command.run(result.input)
  }

  return (
    <form className={styles.filters} onSubmit={submit} noValidate aria-label="카테고리 추가">
      <label>
        새 카테고리 이름
        <input
          value={name}
          maxLength={CATEGORY_NAME_MAX * 2}
          aria-invalid={!!command.error}
          aria-describedby="category-create-error"
          disabled={command.pending}
          onChange={(e) => {
            setName(e.target.value)
            command.setError(undefined)
          }}
          placeholder="예: 사진"
        />
      </label>
      <label>
        표시 순서
        <input
          inputMode="numeric"
          value={order}
          disabled={command.pending}
          onChange={(e) => {
            setOrder(e.target.value.replace(/[^0-9]/g, '').slice(0, 4))
            command.setError(undefined)
          }}
        />
      </label>
      <button className={styles.button} type="submit" disabled={command.pending}>
        {command.pending ? '추가하는 중' : '추가'}
      </button>
      <p id="category-create-error" className={styles.fieldError} role={command.error ? 'alert' : undefined}>
        {command.error}
      </p>
      {done && (
        <p className={styles.success} role="status">
          {done}
        </p>
      )}
    </form>
  )
}

function CategoryRow({ category, onNotice }: { category: AdminCategory; onNotice: Notify }) {
  const [mode, setMode] = useState<'view' | 'edit' | 'confirmDelete'>('view')
  const [name, setName] = useState(category.name)
  const [order, setOrder] = useState(String(category.displayOrder))
  const save = useCategoryCommand(
    (input: { name: string; displayOrder: number }, scope) => updateCategory(category.id, input, scope),
    onNotice,
    () => setMode('view'),
  )
  const remove = useCategoryCommand((_: null, scope) => deleteCategory(category.id, scope), onNotice)
  const problem = save.problem ?? remove.problem
  const error = save.error ?? remove.error
  const pending = save.pending || remove.pending
  const inUse = category.productCount > 0

  if (problem)
    return (
      <tr>
        <td colSpan={5}>
          <AdminAccessNotice problem={problem} />
        </td>
      </tr>
    )

  function submit(event: FormEvent) {
    event.preventDefault()
    const result = validateCategory(name, order)
    if (!result.input) {
      save.setError(result.error)
      return
    }
    save.run(result.input)
  }

  function cancel() {
    setMode('view')
    setName(category.name)
    setOrder(String(category.displayOrder))
    save.setError(undefined)
    remove.setError(undefined)
  }

  return (
    <tr>
      <td className={styles.cellId}>{category.id}</td>
      {mode === 'edit' ? (
        <>
          <td>
            <input
              form={`category-edit-${category.id}`}
              inputMode="numeric"
              aria-label={`${category.name} 표시 순서`}
              value={order}
              size={5}
              disabled={pending}
              onChange={(e) => {
                setOrder(e.target.value.replace(/[^0-9]/g, '').slice(0, 4))
                save.setError(undefined)
              }}
            />
          </td>
          <td>
            <input
              form={`category-edit-${category.id}`}
              aria-label={`${category.name} 새 이름`}
              aria-invalid={!!save.error}
              value={name}
              maxLength={CATEGORY_NAME_MAX * 2}
              disabled={pending}
              onChange={(e) => {
                setName(e.target.value)
                save.setError(undefined)
              }}
            />
          </td>
        </>
      ) : (
        <>
          <td className={styles.cellNum}>{category.displayOrder}</td>
          <td className={styles.cellText}>{category.name}</td>
        </>
      )}
      <td className={styles.cellNum}>{category.productCount.toLocaleString('ko-KR')}개</td>
      <td>
        {mode === 'edit' ? (
          <form id={`category-edit-${category.id}`} className={styles.actions} onSubmit={submit} noValidate>
            <button className={styles.button} type="submit" disabled={pending}>
              {save.pending ? '저장하는 중' : '저장'}
            </button>
            <button
              className={`${styles.button} ${styles.secondary}`}
              type="button"
              disabled={pending}
              onClick={cancel}
            >
              취소
            </button>
          </form>
        ) : mode === 'confirmDelete' ? (
          <div className={styles.actions}>
            <span>{inUse ? '그 사이 상품이 생겨 삭제할 수 없어요.' : '정말 삭제할까요?'}</span>
            {/* 확인 중에 목록이 갱신돼 상품이 생기면 최종 버튼도 막는다. 서버도 409로 막는다. */}
            <button
              className={styles.button}
              type="button"
              disabled={pending || inUse}
              onClick={() => remove.run(null)}
            >
              {remove.pending ? '삭제하는 중' : '삭제'}
            </button>
            <button
              className={`${styles.button} ${styles.secondary}`}
              type="button"
              disabled={pending}
              onClick={cancel}
            >
              취소
            </button>
          </div>
        ) : (
          <div className={styles.actions}>
            <button
              className={`${styles.button} ${styles.secondary}`}
              type="button"
              onClick={() => {
                cancel()
                setMode('edit')
              }}
            >
              수정
            </button>
            <button
              className={`${styles.button} ${styles.secondary}`}
              type="button"
              disabled={inUse}
              aria-describedby={inUse ? `category-in-use-${category.id}` : undefined}
              onClick={() => {
                cancel()
                setMode('confirmDelete')
              }}
            >
              삭제
            </button>
            {inUse && (
              <small id={`category-in-use-${category.id}`} className={styles.help}>
                상품이 있어 삭제할 수 없어요
              </small>
            )}
          </div>
        )}
        <p className={styles.fieldError} role={error ? 'alert' : undefined}>
          {error}
        </p>
      </td>
    </tr>
  )
}
