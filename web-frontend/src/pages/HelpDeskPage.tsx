import { useCallback, useMemo, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Bell, BellOff, Check, Image as ImageIcon, MessageSquareReply, MonitorX, RefreshCw, RotateCcw, Search, Sparkles, X } from 'lucide-react'
import { useAuth } from '../auth/AuthProvider'
import { EmptyState, PageError, PageLoading } from '../components/ui/PageState'
import { useToast } from '../components/ui/ToastProvider'
import { useDialogFocus } from '../components/ui/useDialogFocus'
import { brokenPcApi } from '../features/broken/api'
import { helpDeskApi, type HelpRequest, type HelpRequestStatus } from '../features/helpDesk/api'
import { ScreenshotDialog } from '../features/helpDesk/ScreenshotDialog'
import { HELP_DESK_POLL_MS, useHelpDeskAlerts } from '../features/helpDesk/alerts'

type StatusFilter = HelpRequestStatus | 'all'
type SourceFilter = 'all' | 'STUDENT' | 'AUTO'
const ALL_ROOMS = '__all__'
const NO_ROOM = '강의실 미지정'

function formatDate(value?: string | null) {
  return value ? new Date(value).toLocaleString('ko-KR') : '-'
}

const roomOf = (item: HelpRequest) => item.groupName || NO_ROOM
const placeOf = (item: HelpRequest) => `${roomOf(item)} · ${item.pcName || item.macAddress}`
/** 고장 PC 목록에 남길 메모. 학번·이름은 넣지 않는다. */
const brokenNote = (item: HelpRequest) => `${item.categoryLabel}: ${item.message}`.slice(0, 200)

/** 학생 문의센터 신고와 에이전트가 감지한 고장을 강의실별로 보고 답변·처리한다. */
export function HelpDeskPage() {
  const { hasPermission } = useAuth()
  const canHandle = hasPermission('BROKEN_PC_REGISTER_EDIT')
  const { showToast } = useToast()
  const alerts = useHelpDeskAlerts()
  const queryClient = useQueryClient()
  const [status, setStatus] = useState<StatusFilter>('OPEN')
  const [source, setSource] = useState<SourceFilter>('all')
  const [room, setRoom] = useState(ALL_ROOMS)
  const [search, setSearch] = useState('')
  const [replying, setReplying] = useState<HelpRequest | null>(null)
  const [viewing, setViewing] = useState<HelpRequest | null>(null)
  const loadScreenshot = useCallback(() => helpDeskApi.screenshot(viewing!.id), [viewing])
  const query = useQuery({
    queryKey: ['help-desk', status],
    queryFn: () => helpDeskApi.list(status === 'all' ? undefined : status),
    refetchInterval: HELP_DESK_POLL_MS,
  })
  const invalidate = () => queryClient.invalidateQueries({ queryKey: ['help-desk'] })
  const update = useMutation({
    mutationFn: ({ id, next }: { id: number; next: HelpRequestStatus }) => helpDeskApi.setStatus(id, next),
    onSuccess: async (_, { id, next }) => {
      alerts.acknowledge([id])
      await invalidate()
      showToast(next === 'DONE' ? '처리 완료로 바꿨습니다.' : '다시 처리 전으로 바꿨습니다.')
    },
    onError: (error) => showToast(error instanceof Error ? error.message : '처리 상태를 바꾸지 못했습니다.', 'error'),
  })
  const reply = useMutation({
    mutationFn: ({ id, text, done }: { id: number; text: string; done: boolean }) => helpDeskApi.reply(id, text, done),
    onSuccess: async (_, { id }) => {
      alerts.acknowledge([id])
      setReplying(null)
      await invalidate()
      showToast('답변을 저장했습니다. 학생 PC 문의센터에서 볼 수 있습니다.')
    },
    onError: (error) => showToast(error instanceof Error ? error.message : '답변을 저장하지 못했습니다.', 'error'),
  })

  const markBroken = useMutation({
    mutationFn: (item: HelpRequest) => brokenPcApi.create({ macAddress: item.macAddress, note: brokenNote(item) }),
    onSuccess: async (_, item) => {
      alerts.acknowledge([item.id])
      await queryClient.invalidateQueries({ queryKey: ['broken-pcs'] })
      showToast(`${item.pcName || item.macAddress}을 고장 PC 목록에 올렸습니다.`)
    },
    onError: (error) => showToast(error instanceof Error ? error.message : '고장 PC로 등록하지 못했습니다.', 'error'),
  })

  const bySource = useMemo(() => (query.data || []).filter((item) => source === 'all' || item.source === source), [query.data, source])
  const rooms = useMemo(() => {
    const counts = new Map<string, number>()
    for (const item of bySource) counts.set(roomOf(item), (counts.get(roomOf(item)) || 0) + 1)
    return [...counts.entries()].sort(([left], [right]) => left.localeCompare(right, 'ko-KR'))
  }, [bySource])
  const rows = useMemo(() => {
    const needle = search.trim().toLocaleLowerCase('ko-KR')
    return bySource.filter((item) => {
      if (room !== ALL_ROOMS && roomOf(item) !== room) return false
      if (!needle) return true
      return [item.pcName, item.groupName, item.message, item.categoryLabel, item.ipAddress, item.reply, item.studentNo, item.studentName]
        .some((value) => value?.toLocaleLowerCase('ko-KR').includes(needle))
    })
  }, [bySource, room, search])

  if (!query.data && query.isLoading) return <section className="content-section"><PageLoading /></section>
  if (!query.data && query.error) return <section className="content-section"><PageError message={query.error instanceof Error ? query.error.message : '접수 목록을 불러오지 못했습니다.'} onRetry={() => void query.refetch()} /></section>
  const freshCount = alerts.fresh.size

  return <section className="content-section">
    <header className="page-header">
      <div><h1>문의·고장 접수</h1><p>학생이 바탕화면 문의센터로 보낸 신고와 PC가 스스로 감지한 고장입니다. 새 접수는 바로 이 목록에 나타납니다.</p></div>
      <div className="toolbar-actions">
        <button type="button" className={`button secondary compact${alerts.sound ? ' active' : ''}`} onClick={() => { alerts.setSound(!alerts.sound); if (!alerts.sound) alerts.playSound() }} aria-pressed={alerts.sound}>{alerts.sound ? <Bell size={14} /> : <BellOff size={14} />}{alerts.sound ? '알림음 켜짐' : '알림음 꺼짐'}</button>
        <button type="button" className={`button secondary compact${alerts.blink ? ' active' : ''}`} onClick={() => alerts.setBlink(!alerts.blink)} aria-pressed={alerts.blink}><Sparkles size={14} />{alerts.blink ? '깜빡임 켜짐' : '깜빡임 꺼짐'}</button>
        <button className="icon-button bordered" onClick={() => void query.refetch()} aria-label="새로고침"><RefreshCw size={17} /></button>
      </div>
    </header>
    {alerts.sound && alerts.soundBlocked && <p className="help-hint">브라우저가 아직 알림음을 막고 있습니다. 이 화면을 한 번 누르면 다음 접수부터 소리가 납니다.</p>}
    {freshCount > 0 && <div className={`help-fresh-banner${alerts.blink ? ' blink' : ''}`} role="status"><strong>새 접수 {freshCount}건</strong><span>깜빡이는 줄이 새로 들어온 접수입니다.</span><button type="button" className="button secondary compact" onClick={() => alerts.acknowledge()}><Check size={14} />모두 확인</button></div>}
    {query.isError && <div className="form-error" role="alert">새 데이터 갱신에 실패해 마지막으로 받은 목록을 표시하고 있습니다.</div>}

    <nav className="help-rooms" aria-label="강의실">
      <button type="button" className={room === ALL_ROOMS ? 'active' : ''} onClick={() => setRoom(ALL_ROOMS)}>전체 <b>{bySource.length}</b></button>
      {rooms.map(([name, count]) => <button type="button" key={name} className={room === name ? 'active' : ''} onClick={() => setRoom(name)}>{name} <b>{count}</b></button>)}
    </nav>

    <div className="section-toolbar"><div><h2>{room === ALL_ROOMS ? '전체 강의실' : room}</h2><p>{rows.length}건 표시</p></div><div className="toolbar-actions">
      <label className="toolbar-search"><Search size={16} /><input value={search} onChange={(event) => setSearch(event.target.value)} placeholder="PC, 학번, 이름, 내용 검색" /></label>
      <select value={status} onChange={(event) => setStatus(event.target.value as StatusFilter)} aria-label="처리 상태 필터"><option value="OPEN">처리 전</option><option value="DONE">처리 완료</option><option value="all">전체</option></select>
      <select value={source} onChange={(event) => setSource(event.target.value as SourceFilter)} aria-label="구분 필터"><option value="all">전체 구분</option><option value="STUDENT">학생 신고</option><option value="AUTO">자동 감지</option></select>
    </div></div>
    {!rows.length ? <EmptyState message={status === 'OPEN' ? '처리할 접수가 없습니다.' : '접수 내역이 없습니다.'} /> : <div className="table-scroll"><table className="data-table">
      <thead><tr><th>접수 시각</th>{room === ALL_ROOMS && <th>강의실</th>}<th>PC · 학생</th><th>구분</th><th>내용 · 답변</th><th>상태</th>{canHandle && <th aria-label="처리" />}</tr></thead>
      <tbody>{rows.map((item) => <Row key={item.id} item={item} showRoom={room === ALL_ROOMS} fresh={alerts.fresh.has(item.id)} blink={alerts.blink} canHandle={canHandle} busy={update.isPending || markBroken.isPending}
        onSeen={() => alerts.acknowledge([item.id])} onReply={() => setReplying(item)} onView={() => setViewing(item)}
        onMarkBroken={() => markBroken.mutate(item)} onChange={(next) => update.mutate({ id: item.id, next })} />)}</tbody>
    </table></div>}
    {viewing && <ScreenshotDialog title={placeOf(viewing)} load={loadScreenshot} onClose={() => setViewing(null)} />}
    <ReplyDialog key={replying?.id || 'none'} item={replying} busy={reply.isPending} onClose={() => setReplying(null)}
      onSave={(text, done) => replying && reply.mutate({ id: replying.id, text, done })} />
  </section>
}

function Row({ item, showRoom, fresh, blink, canHandle, busy, onSeen, onReply, onView, onMarkBroken, onChange }: {
  item: HelpRequest
  showRoom: boolean
  fresh: boolean
  blink: boolean
  canHandle: boolean
  busy: boolean
  onSeen: () => void
  onReply: () => void
  onView: () => void
  onMarkBroken: () => void
  onChange: (next: HelpRequestStatus) => void
}) {
  const done = item.status === 'DONE'
  return <tr className={fresh ? `help-row-fresh${blink ? ' blink' : ''}` : undefined} onClick={fresh ? onSeen : undefined}>
    <td>{formatDate(item.createdAt)}{fresh && <span className="help-new">새 접수</span>}</td>
    {showRoom && <td>{roomOf(item)}</td>}
    <td><strong>{item.pcName || item.macAddress}</strong>
      {(item.studentNo || item.studentName) && <span className="help-student">{[item.studentNo, item.studentName].filter(Boolean).join(' ')}</span>}
      {item.hasScreenshot && <button type="button" className="help-shot-button" onClick={(event) => { event.stopPropagation(); onView() }}><ImageIcon size={12} />화면 보기</button>}</td>
    <td><span className={`help-source ${item.source === 'AUTO' ? 'auto' : 'student'}`}>{item.source === 'AUTO' ? '자동 감지' : '학생 신고'}</span> {item.categoryLabel}</td>
    <td className="help-message-cell">{item.message}{item.reply && <p className="help-reply"><b>답변</b> {item.reply}<small>{item.repliedBy || ''} · {formatDate(item.repliedAt)}</small></p>}</td>
    <td>{done ? <span className="status-badge online" title={`${item.resolvedBy || ''} ${formatDate(item.resolvedAt)}`}>처리 완료</span> : <span className="status-badge warning">처리 전</span>}</td>
    {canHandle && <td><div className="row-actions">
      {item.source === 'STUDENT' && <button className="button secondary compact" disabled={busy} onClick={onReply}><MessageSquareReply size={14} />{item.reply ? '답변 수정' : '답변'}</button>}
      {(item.source === 'AUTO' || item.category === 'BROKEN') && !done && <button className="button secondary compact" disabled={busy} onClick={onMarkBroken} title="고장 PC 목록에 올립니다"><MonitorX size={14} />고장 PC로 등록</button>}
      {done
        ? <button className="button secondary compact" disabled={busy} onClick={() => onChange('OPEN')}><RotateCcw size={14} />다시 열기</button>
        : <button className="button primary compact" disabled={busy} onClick={() => onChange('DONE')}><Check size={14} />처리 완료</button>}
    </div></td>}
  </tr>
}

function ReplyDialog({ item, busy, onClose, onSave }: { item: HelpRequest | null; busy: boolean; onClose: () => void; onSave: (text: string, done: boolean) => void }) {
  const [text, setText] = useState(item?.reply || '')
  const [done, setDone] = useState(item?.status !== 'DONE')
  const dialogRef = useDialogFocus<HTMLFormElement>(onClose, busy)
  if (!item) return null
  return <div className="modal-backdrop" role="presentation"><form ref={dialogRef} className="form-dialog" role="dialog" aria-modal="true" aria-labelledby="help-reply-title" tabIndex={-1} onSubmit={(event) => { event.preventDefault(); if (text.trim()) onSave(text.trim(), done && item.status !== 'DONE') }}>
    <button type="button" className="icon-button modal-close" onClick={onClose} disabled={busy} aria-label="닫기"><X size={18} /></button>
    <span className="confirm-icon"><MessageSquareReply size={21} /></span><h2 id="help-reply-title">문의 답변</h2><p>{placeOf(item)} · {item.categoryLabel}{item.studentName ? ` · ${item.studentName}` : ''}</p>
    <blockquote className="help-quote">{item.message}</blockquote>
    <label className="field-label">답변<textarea value={text} onChange={(event) => setText(event.target.value)} maxLength={1000} rows={4} autoFocus placeholder="학생 PC의 문의센터에 그대로 보입니다." /></label>
    {item.status !== 'DONE' && <label className="help-check"><input type="checkbox" checked={done} onChange={(event) => setDone(event.target.checked)} />답변하면서 처리 완료로 표시</label>}
    <div className="modal-actions"><button type="button" className="button secondary" onClick={onClose} disabled={busy}>취소</button><button className="button primary" disabled={!text.trim() || busy}>{busy ? '저장 중' : '답변 저장'}</button></div>
  </form></div>
}
