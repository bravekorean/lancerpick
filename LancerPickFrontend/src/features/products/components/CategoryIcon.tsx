import { Icon } from '../../../shared/components/Icon'
import type { IconName } from '../../../shared/components/Icon'

const icons: Record<string, IconName> = {
  디자인: 'design',
  개발: 'code',
  영상: 'video',
  마케팅: 'marketing',
  번역: 'translate',
  문서: 'document',
  '개발·프로그래밍': 'code',
  '영상·사진': 'video',
  '번역·문서': 'translate',
  '레슨·컨설팅': 'lesson',
  사진: 'camera',
  '음악·오디오': 'music',
  데이터: 'chart',
  전자책: 'book',
  '직무역량 레슨': 'briefcase',
  생활서비스: 'home',
}

export function CategoryIcon({ name, size = 24 }: { name: string; size?: number }) {
  return <Icon name={icons[name] ?? 'document'} size={size} />
}
