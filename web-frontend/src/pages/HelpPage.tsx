import { useState, type FormEvent } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { CheckCircle2 } from 'lucide-react'
import { helpDeskStudentApi, type HelpCategory } from '../features/helpDesk/api'

const REOPEN = '바탕화면의 문의센터 아이콘으로 다시 열어 주세요.'
const CATEGORIES: ReadonlyArray<{ value: HelpCategory; label: string; hint: string; placeholder: string }> = [
  { value: 'BROKEN', label: '고장 신고', hint: '켜지지 않거나 작동하지 않아요', placeholder: '예: 모니터 화면이 안 나와요, 키보드 일부 키가 안 눌려요' },
  { value: 'INCONVENIENCE', label: '불편 신고', hint: '느리거나 쓰기 불편해요', placeholder: '예: 컴퓨터가 너무 느려요, 필요한 프로그램이 없어요' },
  { value: 'OTHER', label: '기타 문의', hint: '그 밖에 알릴 내용', placeholder: '하고 싶은 말을 적어 주세요' },
]
const launchCode = () => new URLSearchParams(window.location.hash.slice(1)).get('code')
const errorText = (error: unknown, fallback: string) => error instanceof Error ? error.message : fallback

/** 학생 PC 바탕화면의 문의센터 아이콘으로 여는 고장·불편 신고 화면. 로그인 없이 그 PC로 접수된다. */
export function HelpPage() {
  const [code] = useState(launchCode)
  const [category, setCategory] = useState<HelpCategory>('BROKEN')
  const [message, setMessage] = useState('')
  const session = useQuery({ queryKey: ['help-desk-session', code], queryFn: () => helpDeskStudentApi.session(code!), enabled: Boolean(code), retry: false })
  const submit = useMutation({ mutationFn: () => helpDeskStudentApi.submit(code!, category, message.trim()) })
  const selected = CATEGORIES.find((item) => item.value === category)!
  const onSubmit = (event: FormEvent) => {
    event.preventDefault()
    if (message.trim().length >= 2 && !submit.isPending) submit.mutate()
  }
  const place = [session.data?.classroomName, session.data?.pcName].filter(Boolean).join(' ')

  return <main className="login-page">
    <section className="login-panel help-panel" aria-labelledby="help-title">
      <div className="login-brand">
        <span className="brand-mark" aria-hidden="true">?</span>
        <div><h1 id="help-title">문의센터</h1><p>{place || '강의실 PC 고장·불편 신고'}</p></div>
      </div>
      {!code ? <p className="teacher-reopen">{REOPEN}</p>
        : session.isError ? <p className="form-error" role="alert">{errorText(session.error, REOPEN)}</p>
        : submit.isSuccess ? <div className="help-done" role="status">
          <CheckCircle2 size={34} />
          <h2>접수했습니다</h2>
          <p>담당자가 확인하고 조치합니다. 더 알릴 내용이 있으면 바탕화면의 문의센터 아이콘을 다시 눌러 주세요.</p>
        </div>
        : <form onSubmit={onSubmit}>
          <fieldset className="help-categories">
            <legend className="field-label">어떤 문제인가요?</legend>
            {CATEGORIES.map((item) => <label key={item.value} className={item.value === category ? 'active' : ''}>
              <input type="radio" name="category" value={item.value} checked={item.value === category} onChange={() => setCategory(item.value)} />
              <strong>{item.label}</strong><span>{item.hint}</span>
            </label>)}
          </fieldset>
          <label className="field-label" htmlFor="help-message">내용</label>
          <textarea id="help-message" className="help-message" value={message} onChange={(event) => setMessage(event.target.value)} maxLength={1000} rows={5} placeholder={selected.placeholder} autoFocus />
          <p className="help-note">이 PC의 이름과 강의실이 함께 전달됩니다. 이름이나 연락처는 적지 않아도 됩니다.</p>
          {submit.isError && <p className="form-error" role="alert">{errorText(submit.error, '보내지 못했습니다. 잠시 후 다시 시도해 주세요.')}</p>}
          <button type="submit" className="button primary login-submit" disabled={message.trim().length < 2 || submit.isPending}>{submit.isPending ? '보내는 중' : '보내기'}</button>
        </form>}
    </section>
  </main>
}
