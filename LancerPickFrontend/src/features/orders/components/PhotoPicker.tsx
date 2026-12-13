import type { usePhotos } from '../usePhotos'
import { useState, useRef } from 'react'
import { ApiError } from '../../../shared/api/client'
import { imageAccept, prepareImage } from '../../products/media'
import { deletePhoto, photoUrl, photoLimits, uploadPhoto, type Purpose } from '../orderMedia'
import styles from './PhotoPicker.module.css'
export function PhotoGrid({ ids = [] }: { ids?: string[] }) {
  if (!ids.length) return null
  return (
    <div className={styles.grid}>
      {ids.map((id, i) => (
        <a key={id} href={photoUrl(id)} target="_blank" rel="noopener noreferrer">
          <img loading="lazy" src={photoUrl(id)} alt={'사진 ' + (i + 1) + ' 새 탭에서 보기'} />
        </a>
      ))}
    </div>
  )
}
type Props = { targetId: string; purpose: Purpose; disabled: boolean; photos: ReturnType<typeof usePhotos> }
export function PhotoPicker({ targetId, purpose, disabled, photos }: Props) {
  const { items, setItems, busy, setBusy } = photos
  const limit = photoLimits[purpose]
  const input = useRef<HTMLInputElement>(null)
  const [notice, setNotice] = useState('')
  async function upload(files: File[], index: number) {
    setBusy(true)
    setNotice('')
    const next = items.slice()
    for (const file of files) {
      next[index] = { file }
      setItems([...next])
      try {
        const { blob, name } = await prepareImage(file)
        const { id } = await uploadPhoto(targetId, purpose, blob, name)
        next[index] = { file, id }
      } catch (e) {
        next[index] = { file, error: e instanceof Error ? e.message : '업로드 실패' }
      }
      setItems([...next])
      index++
    }
    setBusy(false)
  }
  async function remove(index: number) {
    setBusy(true)
    setNotice('')
    const id = items[index].id
    try {
      if (id) await deletePhoto(id)
    } catch (e) {
      if (!(e instanceof ApiError && e.status === 404)) {
        setNotice('사진 삭제에 실패했어요. 다시 시도해 주세요.')
        return
      }
    } finally {
      setBusy(false)
    }
    setItems(items.filter((_, i) => i !== index))
  }
  return (
    <section className={styles.picker}>
      <strong>사진 (선택, 최대 {limit}장)</strong>
      <p>{purpose === 'REVIEW' ? '등록' : '제출'} 후에는 사진도 바꿀 수 없어요.</p>
      {purpose === 'REVIEW' && (
        <p>후기 사진은 상품 페이지에서 누구나 볼 수 있어요. 얼굴·연락처·주소 등 개인정보가 담기지 않게 해 주세요.</p>
      )}
      <input
        hidden
        type="file"
        multiple
        accept={imageAccept}
        ref={input}
        onChange={(e) => {
          const files = Array.from(e.currentTarget.files ?? [])
          e.currentTarget.value = ''
          if (files.length > limit - items.length) {
            setNotice('사진을 ' + (limit - items.length) + '장까지 더 선택할 수 있어요.')
            return
          }
          void upload(files, items.length)
        }}
      />
      <button type="button" disabled={disabled || busy || items.length >= limit} onClick={() => input.current?.click()}>
        사진 추가
      </button>
      <span role="status">{notice}</span>
      <ul className={styles.grid}>
        {items.map(({ id, file, error }, i) => (
          <li key={id ?? i}>
            {id ? (
              <img src={photoUrl(id)} alt={'사진 ' + (i + 1)} />
            ) : error ? (
              <>
                <span role="alert">
                  {file.name} {error}
                </span>
                <button type="button" disabled={disabled || busy} onClick={() => void upload([file], i)}>
                  다시 올리기
                </button>
              </>
            ) : (
              <span role="status">업로드 중…</span>
            )}
            <button type="button" disabled={disabled || busy} onClick={() => void remove(i)}>
              삭제
            </button>
          </li>
        ))}
      </ul>
    </section>
  )
}
