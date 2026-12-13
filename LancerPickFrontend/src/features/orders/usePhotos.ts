import { useEffect, useRef, useState } from 'react'
import { ApiError } from '../../shared/api/client'
import { deletePhoto } from './orderMedia'

type Item = { file: File; id?: string; error?: string }

const UNAVAILABLE = '사용할 수 없는 사진이에요. 지우거나 다시 올려 주세요.'

/**
 * 사진 선택 상태. 서버의 임시 사진은 화면이 ID를 잃으면 지울 방법이 없어 미제출 한도를 차지하므로,
 * 이 훅을 가진 화면이 사라질 때 남은 임시 사진을 최선 노력으로 지운다(실패해도 서버 청소가 처리한다).
 * 제출에 쓰인 사진은 release()로 넘겨 지우지 않는다.
 */
export function usePhotos() {
  const [items, setItems] = useState<Item[]>([])
  const [busy, setBusy] = useState(false)
  const latest = useRef<Item[]>([])
  const owned = useRef(true)
  useEffect(() => {
    latest.current = items
  }, [items])
  useEffect(
    () => () => {
      if (!owned.current) return
      for (const item of latest.current) if (item.id) void deletePhoto(item.id).catch(() => undefined)
    },
    [],
  )
  return {
    items,
    setItems,
    busy,
    setBusy,
    ids: items.flatMap((item) => (item.id ? [item.id] : [])),
    pending: busy || items.some((item) => !item.id),
    /** 제출이 끝나 사진이 연결됐다. 목록을 비우고 지우지 않는다. */
    reset() {
      latest.current = []
      setItems([])
    },
    /** 결과가 정해지지 않은 제출에 쓰였다. 화면을 떠나도 지우지 않는다. */
    release() {
      owned.current = false
    },
    /** 제출이 확정적으로 실패해 사진이 다시 이 화면 몫이 됐다. */
    reclaim() {
      owned.current = true
    },
    /**
     * 409 MEDIA_UNAVAILABLE이면 연결되지 않은 사진을 "다시 올리기" 상태로 바꾸고 true를 돌려준다.
     * 서버는 몇 번째 사진인지(fieldErrors의 photoIds[n])만 알려 준다. 위치가 없으면 보낸 사진 모두를 다시 올리게 한다.
     */
    markUnavailable(error: unknown, sent: string[]) {
      if (!(error instanceof ApiError) || error.code !== 'MEDIA_UNAVAILABLE') return false
      const failed = new Set(
        (error.fieldErrors ?? []).flatMap((field) => {
          const index = /^photoIds\[(\d+)\]$/.exec(field.field)?.[1]
          const id = index === undefined ? undefined : sent[Number(index)]
          return id ? [id] : []
        }),
      )
      const unusable = failed.size ? failed : new Set(sent)
      setItems((current) =>
        current.map((item) => (item.id && unusable.has(item.id) ? { file: item.file, error: UNAVAILABLE } : item)),
      )
      return true
    },
  }
}
