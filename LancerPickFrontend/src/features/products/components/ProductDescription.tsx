import { useState } from 'react'
import { attachmentUrl, formatBytes, mediaUrl, parseDescription, type ProductAttachment } from '../media'
import styles from './ProductDescription.module.css'

/**
 * 판매글 본문. 일반 텍스트로 출력하고(HTML 해석 없음), 한 줄 전체가 사진 표시줄인 곳만 사진으로 바꾼다. 사진 주소는 서버가 권한을 확인한 뒤
 * 내려준다.
 */
export function ProductDescription({ text, className }: { text: string; className?: string }) {
  return (
    <div className={`${styles.description} ${className ?? ''}`}>
      {parseDescription(text).map((segment, index) =>
        segment.kind === 'text' ? (
          <p key={index}>{segment.text}</p>
        ) : (
          <DescriptionImage key={`${segment.id}-${index}`} id={segment.id} />
        ),
      )}
    </div>
  )
}

function DescriptionImage({ id }: { id: string }) {
  const [failed, setFailed] = useState(false)
  const src = mediaUrl(id)
  if (failed) return <p className={styles.missing}>사진을 불러오지 못했어요.</p>
  return (
    <figure className={styles.figure}>
      <a href={src} target="_blank" rel="noopener noreferrer" aria-label="사진 원본 보기 (새 창)">
        <img src={src} alt="판매자가 올린 사진" loading="lazy" decoding="async" onError={() => setFailed(true)} />
      </a>
    </figure>
  )
}

export function ProductAttachmentList({
  productId,
  attachments,
}: {
  productId: string
  attachments: ProductAttachment[]
}) {
  if (attachments.length === 0) return null
  return (
    <ul className={styles.attachments} aria-label="첨부 파일">
      {attachments.map((attachment) => (
        <li key={attachment.id}>
          <a href={attachmentUrl(productId, attachment.id)} download={attachment.name}>
            <span className={styles.fileName}>{attachment.name}</span>
            <span className={styles.fileSize}>{formatBytes(attachment.size)}</span>
            <span className={styles.download}>내려받기</span>
          </a>
        </li>
      ))}
    </ul>
  )
}
