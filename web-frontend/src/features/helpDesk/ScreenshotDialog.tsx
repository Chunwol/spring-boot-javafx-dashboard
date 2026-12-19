import { useEffect, useState } from 'react'
import { Image as ImageIcon, X } from 'lucide-react'
import { useDialogFocus } from '../../components/ui/useDialogFocus'

/** 접수와 함께 온 학생 화면을 크게 본다. 관리자 화면과 교수PC 감독창이 같이 쓴다. */
export function ScreenshotDialog({ title, load, onClose }: { title: string; load: () => Promise<Blob | null>; onClose: () => void }) {
  const [url, setUrl] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const dialogRef = useDialogFocus<HTMLDivElement>(onClose, false)
  useEffect(() => {
    let created: string | null = null
    let cancelled = false
    load().then((blob) => {
      if (cancelled) return
      if (!blob) { setError('함께 보낸 화면이 없습니다.'); return }
      created = URL.createObjectURL(blob)
      setUrl(created)
    }).catch((reason: unknown) => { if (!cancelled) setError(reason instanceof Error ? reason.message : '화면을 불러오지 못했습니다.') })
    return () => {
      cancelled = true
      if (created) URL.revokeObjectURL(created)
    }
  }, [load])
  return <div className="modal-backdrop" role="presentation"><div ref={dialogRef} className="form-dialog help-shot-dialog" role="dialog" aria-modal="true" aria-labelledby="help-shot-title" tabIndex={-1}>
    <button type="button" className="icon-button modal-close" onClick={onClose} aria-label="닫기"><X size={18} /></button>
    <span className="confirm-icon"><ImageIcon size={21} /></span><h2 id="help-shot-title">함께 보낸 화면</h2><p>{title}</p>
    {error ? <p className="form-error" role="alert">{error}</p> : url ? <img src={url} alt="학생이 함께 보낸 화면" /> : <p className="help-empty">불러오는 중입니다.</p>}
  </div></div>
}
