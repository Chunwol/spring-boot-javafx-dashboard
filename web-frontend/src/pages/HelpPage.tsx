import { useEffect, useRef, useState, type FormEvent } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { CheckCircle2, MessageSquareReply, Send } from 'lucide-react'
import { helpDeskStudentApi, type HelpCategory, type StudentHelpRequest } from '../features/helpDesk/api'

const REOPEN = '바탕화면의 문의센터 아이콘으로 다시 열어 주세요.'
const CATEGORIES: ReadonlyArray<{ value: HelpCategory; label: string; hint: string; placeholder: string }> = [
  { value: 'BROKEN', label: '고장 신고', hint: '켜지지 않거나 작동하지 않아요', placeholder: '예: 모니터 화면이 안 나와요, 키보드 일부 키가 안 눌려요' },
  { value: 'INCONVENIENCE', label: '불편 신고', hint: '느리거나 쓰기 불편해요', placeholder: '예: 컴퓨터가 너무 느려요, 필요한 프로그램이 없어요' },
  { value: 'OTHER', label: '기타 문의', hint: '그 밖에 알릴 내용', placeholder: '하고 싶은 말을 적어 주세요' },
]
const MINE_POLL_MS = 20_000
const launchCode = () => new URLSearchParams(window.location.hash.slice(1)).get('code')
const errorText = (error: unknown, fallback: string) => error instanceof Error ? error.message : fallback
const formatDate = (value?: string | null) => value ? new Date(value).toLocaleString('ko-KR', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' }) : ''

/** 학생 PC 바탕화면의 문의센터 아이콘으로 여는 화면. 로그인 없이 그 PC로 접수되고, 답변도 여기서 본다. */
export function HelpPage() {
  const [code] = useState(launchCode)
  const session = useQuery({ queryKey: ['help-desk-session', code], queryFn: () => helpDeskStudentApi.session(code!), enabled: Boolean(code), retry: false })
  const place = [session.data?.classroomName, session.data?.pcName].filter(Boolean).join(' ')

  return <div className="help-shell">
    <header className="help-topbar">
      <span className="help-logo" aria-hidden="true">DC</span>
      <strong>통합 강의실 관제</strong>
      <span className="help-topbar-divider" aria-hidden="true" />
      <span>문의센터</span>
      {place && <span className="help-place">{place}</span>}
    </header>
    <main className="help-content">
      <section className="content-section">
        <header className="page-header"><div><h1>문의센터</h1><p>이 PC의 고장이나 불편한 점을 알려 주세요. 담당자가 확인하고 이 화면에 답변을 남깁니다.</p></div></header>
        {!code ? <p className="help-empty">{REOPEN}</p>
          : session.isError ? <p className="form-error" role="alert">{errorText(session.error, REOPEN)}</p>
          : <div className="help-layout"><HelpForm code={code} /><HelpHistory code={code} /></div>}
      </section>
    </main>
  </div>
}

function HelpForm({ code }: { code: string }) {
  const [category, setCategory] = useState<HelpCategory>('BROKEN')
  const [message, setMessage] = useState('')
  const [sent, setSent] = useState(false)
  const submit = useMutation({
    mutationFn: () => helpDeskStudentApi.submit(code, category, message.trim()),
    onSuccess: () => { setSent(true); setMessage('') },
  })
  const selected = CATEGORIES.find((item) => item.value === category)!
  const onSubmit = (event: FormEvent) => {
    event.preventDefault()
    if (message.trim().length >= 2 && !submit.isPending) submit.mutate()
  }

  return <form className="management-form help-form" onSubmit={onSubmit}>
    <div className="management-form-header"><div><h2>새 문의</h2><p>이 PC의 이름과 강의실이 함께 전달됩니다. 이름이나 연락처는 적지 않아도 됩니다.</p></div></div>
    <div className="segmented-text help-categories" role="radiogroup" aria-label="문의 유형">
      {CATEGORIES.map((item) => <button key={item.value} type="button" role="radio" aria-checked={item.value === category} className={item.value === category ? 'active' : ''} onClick={() => setCategory(item.value)}>{item.label}</button>)}
    </div>
    <p className="help-category-hint">{selected.hint}</p>
    <label className="field-label" htmlFor="help-message">내용</label>
    <textarea id="help-message" className="help-message" value={message} onChange={(event) => { setMessage(event.target.value); setSent(false) }} maxLength={1000} rows={6} placeholder={selected.placeholder} autoFocus />
    <div className="help-form-footer">
      <small>{message.length}/1000</small>
      <button type="submit" className="button primary" disabled={message.trim().length < 2 || submit.isPending}><Send size={15} />{submit.isPending ? '보내는 중' : '보내기'}</button>
    </div>
    {submit.isError && <p className="form-error" role="alert">{errorText(submit.error, '보내지 못했습니다. 잠시 후 다시 시도해 주세요.')}</p>}
    {sent && <p className="help-sent" role="status"><CheckCircle2 size={16} />접수했습니다. 답변은 오른쪽 목록에 표시됩니다.</p>}
  </form>
}

function HelpHistory({ code }: { code: string }) {
  const mine = useQuery({ queryKey: ['help-desk-mine', code], queryFn: () => helpDeskStudentApi.mine(code), refetchInterval: MINE_POLL_MS, retry: false })
  // 화면을 연 뒤에 도착한 답변만 깜빡인다.
  const knownReplies = useRef<Set<number> | null>(null)
  const [newReplies, setNewReplies] = useState<ReadonlySet<number>>(new Set())
  useEffect(() => {
    if (!mine.data) return
    const replied = mine.data.filter((item) => item.reply).map((item) => item.id)
    if (!knownReplies.current) {
      knownReplies.current = new Set(replied)
      return
    }
    const known = knownReplies.current
    const arrived = replied.filter((id) => !known.has(id))
    if (!arrived.length) return
    arrived.forEach((id) => known.add(id))
    setNewReplies((current) => new Set([...current, ...arrived]))
  }, [mine.data])

  return <section className="help-history" aria-labelledby="help-history-title">
    <div className="section-toolbar"><div><h2 id="help-history-title">이 PC의 문의</h2><p>최근 7일 · 답변이 오면 여기에 표시됩니다</p></div></div>
    {mine.isError ? <p className="form-error" role="alert">{errorText(mine.error, REOPEN)}</p>
      : !mine.data ? <p className="help-empty">불러오는 중입니다.</p>
      : !mine.data.length ? <p className="help-empty">아직 보낸 문의가 없습니다.</p>
      : <ol className="help-cards">{mine.data.map((item) => <HelpCard key={item.id} item={item} fresh={newReplies.has(item.id)} />)}</ol>}
  </section>
}

function HelpCard({ item, fresh }: { item: StudentHelpRequest; fresh: boolean }) {
  const badge = item.reply ? { tone: 'online', label: '답변 완료' } : item.status === 'DONE' ? { tone: 'online', label: '처리 완료' } : { tone: 'warning', label: '확인 중' }
  return <li className={`help-card${fresh ? ' fresh' : ''}`}>
    <div className="help-card-head"><strong>{item.categoryLabel}</strong><time>{formatDate(item.createdAt)}</time><span className={`status-badge ${badge.tone}`}>{badge.label}</span></div>
    <p>{item.message}</p>
    {item.reply && <div className="help-answer"><MessageSquareReply size={15} /><div><b>담당자 답변{fresh ? ' · 새 답변' : ''}</b><p>{item.reply}</p><time>{formatDate(item.repliedAt)}</time></div></div>}
  </li>
}
