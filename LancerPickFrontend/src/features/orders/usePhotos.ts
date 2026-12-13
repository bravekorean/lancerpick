import { useState } from 'react'
type Item = { file: File; id?: string; error?: string }
export function usePhotos() {
  const [items, setItems] = useState<Item[]>([])
  const [busy, setBusy] = useState(false)
  return {
    items,
    setItems,
    busy,
    setBusy,
    ids: items.flatMap((item) => (item.id ? [item.id] : [])),
    pending: busy || items.some((item) => !item.id),
  }
}
