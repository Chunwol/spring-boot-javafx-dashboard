import { useEffect, useRef, useState, type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { CheckCircle2, MessageSquareReply, Search, Send } from 'lucide-react'
import { helpDeskStudentApi, type HelpCategory, type StudentHelpRequest, type StudentIdentity } from '../features/helpDesk/api'

const REOPEN = '바탕화면의 문의센터 아이콘으로 다시 열어 주세요.'
const CATEGORIES: ReadonlyArray<{ value: HelpCategory; label: string; hint: string; placeholder: string }> = [
  { value: 'BROKEN', label: '고장 신고', hint: '켜지지 않거나 작동하지 않아요', placeholder: '예: 모니터 화면이 안 나와요, 키보드 일부 키가 안 눌려요' },
  { value: 'INCONVENIENCE', label: '불편 신고', hint: '느리거나 쓰기 불편해요', placeholder: '예: 컴퓨터가 너무 느려요, 필요한 프로그램이 없어요' },
  { value: 'OTHER', label: '기타 문의', hint: '그 밖에 알릴 내용', placeholder: '하고 싶은 말을 적어 주세요' },
]
const MINE_POLL_MS = 20_000
const PREVIEW_TRIES = 8
const PREVIEW_RETRY_MS = 1_500
const IDENTITY_KEY = 'helpDesk.student'
const STUDENT_NO_PATTERN = /^[0-9A-Za-z-]{4,20}$/
const validIdentity = (student: StudentIdentity) => STUDENT_NO_PATTERN.test(student.studentNo.trim()) && student.studentName.trim().length > 0
const cleanIdentity = (student: StudentIdentity): StudentIdentity => ({ studentNo: student.studentNo.trim(), studentName: student.studentName.trim() })
/** 공용 PC라서 창을 닫으면 지워지는 sessionStorage에만 둔다. */
function storedIdentity(): StudentIdentity {
  try {
    const saved = JSON.parse(window.sessionStorage.getItem(IDENTITY_KEY) || '{}') as Partial<StudentIdentity>
    return { studentNo: saved.studentNo ?? '', studentName: saved.studentName ?? '' }
  } catch {
    return { studentNo: '', studentName: '' }
  }
}
const formatNow = (value: Date) => value.toLocaleString('ko-KR', { year: 'numeric', month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit' })
const launchCode = () => new URLSearchParams(window.location.hash.slice(1)).get('code')
const errorText = (error: unknown, fallback: string) => error instanceof Error ? error.message : fallback
const formatDate = (value?: string | null) => value ? new Date(value).toLocaleString('ko-KR', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' }) : ''

/** 학생 PC 바탕화면의 문의센터 아이콘으로 여는 화면. 로그인 없이 그 PC로 접수되고, 답변도 여기서 본다. */
export function HelpPage() {
  const [code] = useState(launchCode)
  const [student, setStudent] = useState<StudentIdentity>(storedIdentity)
  // 내역은 학번·이름을 다 적고 보내거나 조회를 누른 뒤에만 불러온다.
  const [lookup, setLookup] = useState<StudentIdentity | null>(() => validIdentity(storedIdentity()) ? cleanIdentity(storedIdentity()) : null)
  const changeStudent = (next: StudentIdentity) => {
    setStudent(next)
    try { window.sessionStorage.setItem(IDENTITY_KEY, JSON.stringify(next)) } catch { /* 저장 못 해도 화면은 그대로 쓴다 */ }
  }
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
          : <div className="help-layout">
            <HelpForm code={code} student={student} onStudentChange={changeStudent} onSent={() => setLookup(cleanIdentity(student))} />
            <HelpHistory code={code} lookup={lookup} canLookup={validIdentity(student)} onLookup={() => setLookup(cleanIdentity(student))} />
          </div>}
      </section>
    </main>
  </div>
}

/** 1초마다 바뀌는 현재 시각. 실제 접수 시각은 서버가 받은 시각으로 기록한다. */
function useNow() {
  const [now, setNow] = useState(() => new Date())
  useEffect(() => {
    const timer = window.setInterval(() => setNow(new Date()), 1_000)
    return () => window.clearInterval(timer)
  }, [])
  return now
}

/** 아이콘을 누른 순간 찍힌 화면을 몇 번 나눠 받아 온다. 로그인 화면이 없거나 늦으면 없이 보낸다. */
function useScreenPreview(code: string, generation: number) {
  const [url, setUrl] = useState<string | null>(null)
  const [waiting, setWaiting] = useState(true)
  useEffect(() => {
    let cancelled = false
    let created: string | null = null
    let tries = 0
    let timer = 0
    setUrl(null)
    setWaiting(generation === 0)
    if (generation > 0) return () => undefined
    const load = async () => {
      tries += 1
      const blob = await helpDeskStudentApi.preview(code).catch(() => null)
      if (cancelled) return
      if (blob) {
        created = URL.createObjectURL(blob)
        setUrl(created)
        setWaiting(false)
      } else if (tries < PREVIEW_TRIES) {
        timer = window.setTimeout(load, PREVIEW_RETRY_MS)
      } else {
        setWaiting(false)
      }
    }
    void load()
    return () => {
      cancelled = true
      window.clearTimeout(timer)
      if (created) URL.revokeObjectURL(created)
    }
  }, [code, generation])
  return { url, waiting }
}

function HelpForm({ code, student, onStudentChange, onSent }: { code: string; student: StudentIdentity; onStudentChange: (next: StudentIdentity) => void; onSent: () => void }) {
  const queryClient = useQueryClient()
  const now = useNow()
  const [category, setCategory] = useState<HelpCategory>('BROKEN')
  const [message, setMessage] = useState('')
  const [includeScreen, setIncludeScreen] = useState(true)
  const [sentAt, setSentAt] = useState<string | null>(null)
  // 화면은 접수 한 건에만 붙는다. 보낸 뒤에는 미리 보기를 내린다.
  const [sentCount, setSentCount] = useState(0)
  const preview = useScreenPreview(code, sentCount)
  const submit = useMutation({
    mutationFn: () => helpDeskStudentApi.submit(code, { ...cleanIdentity(student), category, message: message.trim(), includeScreenshot: includeScreen && Boolean(preview.url) }),
    onSuccess: (result) => {
      setSentAt(result.createdAt)
      setMessage('')
      setSentCount((count) => count + 1)
      onSent()
      void queryClient.invalidateQueries({ queryKey: ['help-desk-mine'] })
    },
  })
  const selected = CATEGORIES.find((item) => item.value === category)!
  const studentNoInvalid = student.studentNo.trim().length > 0 && !STUDENT_NO_PATTERN.test(student.studentNo.trim())
  const ready = validIdentity(student) && message.trim().length >= 2
  const onSubmit = (event: FormEvent) => {
    event.preventDefault()
    if (ready && !submit.isPending) submit.mutate()
  }

  return <form className="management-form help-form" onSubmit={onSubmit}>
    <div className="management-form-header"><div><h2>새 문의</h2><p>이 PC의 이름과 강의실이 함께 전달됩니다. 학번과 이름은 담당자와 이 강의실 교수님만 보고, 90일 뒤 지워집니다.</p></div></div>
    <div className="help-identity">
      <label className="field-label">학번
        <input value={student.studentNo} onChange={(event) => { onStudentChange({ ...student, studentNo: event.target.value }); setSentAt(null) }} maxLength={20} inputMode="text" autoComplete="off" placeholder="예: 20231234" aria-invalid={studentNoInvalid} autoFocus />
      </label>
      <label className="field-label">이름
        <input value={student.studentName} onChange={(event) => { onStudentChange({ ...student, studentName: event.target.value }); setSentAt(null) }} maxLength={30} autoComplete="off" placeholder="예: 홍길동" />
      </label>
      <label className="field-label">접수 시각
        <input value={formatNow(now)} readOnly aria-readonly="true" tabIndex={-1} />
      </label>
    </div>
    {studentNoInvalid && <p className="form-error">학번은 숫자나 영문 4~20자로 적어 주세요.</p>}
    <div className="segmented-text help-categories" role="radiogroup" aria-label="문의 유형">
      {CATEGORIES.map((item) => <button key={item.value} type="button" role="radio" aria-checked={item.value === category} className={item.value === category ? 'active' : ''} onClick={() => setCategory(item.value)}>{item.label}</button>)}
    </div>
    <p className="help-category-hint">{selected.hint}</p>
    <label className="field-label" htmlFor="help-message">내용</label>
    <textarea id="help-message" className="help-message" value={message} onChange={(event) => { setMessage(event.target.value); setSentAt(null) }} maxLength={1000} rows={6} placeholder={selected.placeholder} />
    <div className="help-screen">
      {preview.url ? <>
        <label className="help-screen-toggle"><input type="checkbox" checked={includeScreen} onChange={(event) => setIncludeScreen(event.target.checked)} />지금 화면 함께 보내기</label>
        <img src={preview.url} alt="함께 보낼 화면" className={includeScreen ? '' : 'excluded'} />
        <small>아이콘을 누른 순간의 화면입니다. 개인 정보가 보이면 체크를 풀어 주세요.</small>
      </> : <small>{preview.waiting ? '화면을 불러오는 중입니다.' : '함께 보낼 화면이 없습니다. 내용만 보냅니다.'}</small>}
    </div>
    <div className="help-form-footer">
      <small>{message.length}/1000</small>
      <button type="submit" className="button primary" disabled={!ready || submit.isPending}><Send size={15} />{submit.isPending ? '보내는 중' : '보내기'}</button>
    </div>
    {submit.isError && <p className="form-error" role="alert">{errorText(submit.error, '보내지 못했습니다. 잠시 후 다시 시도해 주세요.')}</p>}
    {sentAt && <p className="help-sent" role="status"><CheckCircle2 size={16} />{formatNow(new Date(sentAt))}에 접수했습니다. 답변은 내 문의 목록에 표시됩니다.</p>}
  </form>
}

function HelpHistory({ code, lookup, canLookup, onLookup }: { code: string; lookup: StudentIdentity | null; canLookup: boolean; onLookup: () => void }) {
  const mine = useQuery({
    queryKey: ['help-desk-mine', code, lookup?.studentNo, lookup?.studentName],
    queryFn: () => helpDeskStudentApi.mine(code, lookup!),
    enabled: Boolean(lookup),
    refetchInterval: MINE_POLL_MS,
    retry: false,
  })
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
    <div className="section-toolbar">
      <div><h2 id="help-history-title">내 문의</h2><p>같은 학번·이름으로 최근 7일 동안 보낸 문의 · 답변이 오면 여기에 표시됩니다</p></div>
      <button type="button" className="button" onClick={onLookup} disabled={!canLookup}><Search size={15} />내 문의 보기</button>
    </div>
    {!lookup ? <p className="help-empty">학번과 이름을 적으면 내 문의와 답변을 볼 수 있습니다.</p>
      : mine.isError ? <p className="form-error" role="alert">{errorText(mine.error, REOPEN)}</p>
      : !mine.data ? <p className="help-empty">불러오는 중입니다.</p>
      : !mine.data.length ? <p className="help-empty">아직 보낸 문의가 없습니다.</p>
      : <ol className="help-cards">{mine.data.map((item) => <HelpCard key={item.id} item={item} fresh={newReplies.has(item.id)} />)}</ol>}
  </section>
}

function HelpCard({ item, fresh }: { item: StudentHelpRequest; fresh: boolean }) {
  const badge = item.reply ? { tone: 'online', label: '답변 완료' } : item.status === 'DONE' ? { tone: 'online', label: '처리 완료' } : { tone: 'warning', label: '확인 중' }
  return <li className={`help-card${fresh ? ' fresh' : ''}`}>
    <div className="help-card-head"><strong>{item.categoryLabel}</strong>{item.pcName && <span className="help-card-pc">{item.pcName}</span>}<time>{formatDate(item.createdAt)}</time><span className={`status-badge ${badge.tone}`}>{badge.label}</span></div>
    <p>{item.message}</p>
    {item.reply && <div className="help-answer"><MessageSquareReply size={15} /><div><b>담당자 답변{fresh ? ' · 새 답변' : ''}</b><p>{item.reply}</p><time>{formatDate(item.repliedAt)}</time></div></div>}
  </li>
}
