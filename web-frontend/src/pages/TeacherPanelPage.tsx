import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Check, Image as ImageIcon, LockKeyhole, Megaphone, MessageSquareReply, Power, RefreshCw, RotateCw, Unlock, X } from 'lucide-react'
import type { HelpRequest } from '../features/helpDesk/api'
import { ScreenshotDialog } from '../features/helpDesk/ScreenshotDialog'
import { useDialogFocus } from '../components/ui/useDialogFocus'
import { ApiError } from '../api/client'
import { ConfirmDialog } from '../components/ui/ConfirmDialog'
import { PageError, PageLoading } from '../components/ui/PageState'
import { useToast } from '../components/ui/ToastProvider'
import type { ClassroomExamUpdate } from '../features/exam/api'
import { lockdownDetailLabel, lockdownSummary, toggleDialogCopy, type StatusChip } from '../features/exam/model'
import { ScreenWallTile } from '../features/remoteControl/ClassroomScreenWall'
import { RemoteControlDialog } from '../features/remoteControl/RemoteControlDialog'
import {
  canStartScreenWallPc,
  nextScreenWallStartCount,
  screenWallPcs,
  SCREEN_WALL_BATCH_INTERVAL_MS,
  SCREEN_WALL_BATCH_SIZE,
} from '../features/remoteControl/screenWall'
import { closeTeacherScreensOnPageExit, teacherPanelApi, teacherScreenSessions, type TeacherPanelState, type TeacherPowerAction, type TeacherRecord } from '../features/teacherPanel/api'
import '../features/remoteControl/screen-wall.css'
import type { PcStatus } from '../types/dashboard'

// 감독창은 시험 스위치만 다룬다. 교수PC 초기화는 관리자 화면에서만 바꾼다.
type TeacherSwitch = Exclude<keyof ClassroomExamUpdate, 'teacherResetEnabled'>
const TOKEN_KEY = 'teacherPanelToken'
const POWER_COPY: Record<TeacherPowerAction, { label: string; title: string; description: string; done: string; danger: boolean }> = {
  WOL: { label: '전체 켜기', title: '학생 PC 전체 켜기', description: '꺼져 있는 학생 PC를 모두 켭니다.', done: '켜기 신호를 보냈습니다.', danger: false },
  REBOOT: { label: '전체 재부팅', title: '학생 PC 전체 재부팅', description: '켜져 있는 학생 PC를 모두 다시 시작합니다. 학생이 작업 중인 내용은 저장되지 않을 수 있습니다.', done: '재부팅을 요청했습니다.', danger: true },
  SHUTDOWN: { label: '전체 끄기', title: '학생 PC 전체 끄기', description: '켜져 있는 학생 PC를 모두 끕니다. 학생이 작업 중인 내용은 저장되지 않을 수 있습니다.', done: '전원 끄기를 요청했습니다.', danger: true },
}
const SINGLE_POWER_COPY: Record<TeacherPowerAction, { label: string; description: string }> = {
  WOL: { label: '켜기', description: '꺼져 있는 이 PC를 켭니다.' },
  REBOOT: { label: '재부팅', description: '이 PC를 다시 시작합니다. 학생이 작업 중인 내용은 저장되지 않을 수 있습니다.' },
  SHUTDOWN: { label: '끄기', description: '이 PC를 끕니다. 학생이 작업 중인 내용은 저장되지 않을 수 있습니다.' },
}
type PowerTarget = { action: TeacherPowerAction; pc?: { macAddress: string; pcName?: string | null } }
type TextTask = { kind: 'lock' } | { kind: 'notice' } | { kind: 'reply'; request: HelpRequest }
const REOPEN = '바탕화면의 시험 감독 아이콘으로 다시 열어 주세요.'
const errorText = (error: unknown, fallback: string) => error instanceof Error ? error.message : fallback
const launchCode = () => new URLSearchParams(window.location.hash.slice(1)).get('code')

export function TeacherPanelPage() {
  const [code] = useState(launchCode)
  // 아이콘으로 새로 열면(코드가 있으면) 이전 세션을 이어 쓰지 않고 비밀번호를 다시 묻는다.
  const [token, setToken] = useState(() => launchCode() ? null : sessionStorage.getItem(TOKEN_KEY))
  const signedIn = (next: string) => {
    sessionStorage.setItem(TOKEN_KEY, next)
    window.history.replaceState(null, '', window.location.pathname)
    setToken(next)
  }
  const signOut = useCallback(() => {
    sessionStorage.removeItem(TOKEN_KEY)
    setToken(null)
  }, [])

  if (token) return <TeacherDashboard token={token} onExpired={signOut} />
  return <TeacherLogin code={code} onSignedIn={signedIn} />
}

function TeacherLogin({ code, onSignedIn }: { code: string | null; onSignedIn: (token: string) => void }) {
  const [password, setPassword] = useState('')
  const login = useMutation({
    mutationFn: () => teacherPanelApi.login(code!, password),
    onSuccess: ({ token }) => onSignedIn(token),
  })
  const submit = (event: FormEvent) => {
    event.preventDefault()
    if (password) login.mutate()
  }

  return <main className="login-page">
    <section className="login-panel" aria-labelledby="teacher-title">
      <div className="login-brand">
        <span className="brand-mark" aria-hidden="true">DC</span>
        <div><h1 id="teacher-title">시험 감독</h1><p>교수PC 전용</p></div>
      </div>
      {!code ? <p className="teacher-reopen">{REOPEN}</p> : <form onSubmit={submit}>
        <label className="field-label" htmlFor="teacher-password">비밀번호</label>
        <div className="input-with-icon"><LockKeyhole size={17} /><input id="teacher-password" type="password" value={password} onChange={(event) => setPassword(event.target.value)} autoFocus autoComplete="off" /></div>
        {login.isError && <p className="form-error" role="alert">{errorText(login.error, '열지 못했습니다.')}</p>}
        <button type="submit" className="button primary login-submit teacher-submit" disabled={!password || login.isPending}>{login.isPending ? '확인 중' : '열기'}</button>
      </form>}
    </section>
  </main>
}

function TeacherDashboard({ token, onExpired }: { token: string; onExpired: () => void }) {
  const { showToast } = useToast()
  const queryClient = useQueryClient()
  const queryKey = ['teacher-panel', token]
  const state = useQuery({ queryKey, queryFn: () => teacherPanelApi.state(token), refetchInterval: 3_000, refetchIntervalInBackground: true })
  const [pending, setPending] = useState<{ field: TeacherSwitch; enabled: boolean } | null>(null)
  const [confirmRelease, setConfirmRelease] = useState(false)
  const [powerAction, setPowerAction] = useState<PowerTarget | null>(null)
  const [textTask, setTextTask] = useState<TextTask | null>(null)
  const [viewing, setViewing] = useState<HelpRequest | null>(null)
  const loadScreenshot = useCallback(() => teacherPanelApi.screenshot(token, viewing!.id), [token, viewing])
  const expired = state.error instanceof ApiError && state.error.status === 401

  useEffect(() => { if (expired) onExpired() }, [expired, onExpired])

  const toggle = useMutation({
    mutationFn: ({ field, enabled }: { field: TeacherSwitch; enabled: boolean }) => teacherPanelApi.update(token, { [field]: enabled }),
    onSuccess: async () => { setPending(null); await queryClient.invalidateQueries({ queryKey }); showToast('설정을 저장했습니다. PC에는 30초 안에 반영됩니다.') },
    onError: (error) => showToast(errorText(error, '설정을 저장하지 못했습니다.'), 'error'),
  })
  const release = useMutation({
    mutationFn: (macAddress?: string) => teacherPanelApi.release(token, macAddress),
    onSuccess: async ({ released }) => { setConfirmRelease(false); await queryClient.invalidateQueries({ queryKey }); showToast(`${released}대의 잠금 해제를 요청했습니다.`) },
    onError: (error) => showToast(errorText(error, '잠금을 해제하지 못했습니다.'), 'error'),
  })

  const power = useMutation({
    mutationFn: ({ action, pc }: PowerTarget) => teacherPanelApi.power(token, action, pc?.macAddress),
    onSuccess: ({ queued }, { action, pc }) => {
      setPowerAction(null)
      if (pc) showToast(queued ? `${pc.pcName || pc.macAddress} ${SINGLE_POWER_COPY[action].label}을 요청했습니다.` : '명령을 보내지 못했습니다. 잠시 후 다시 시도하세요.')
      else showToast(queued ? `${POWER_COPY[action].done} (${queued}건)` : '대상 PC가 없습니다.')
    },
    onError: (error) => showToast(errorText(error, '전원 명령을 보내지 못했습니다.'), 'error'),
  })

  const refresh = () => queryClient.invalidateQueries({ queryKey })
  const screenLock = useMutation({
    mutationFn: ({ locked, message }: { locked: boolean; message?: string }) => teacherPanelApi.screenLock(token, locked, message),
    onSuccess: async (_, { locked }) => { setTextTask(null); await refresh(); showToast(locked ? '학생 PC 화면을 잠갔습니다. 30초 안에 반영됩니다.' : '화면 잠금을 풀었습니다. 30초 안에 반영됩니다.') },
    onError: (error) => showToast(errorText(error, '화면 잠금을 바꾸지 못했습니다.'), 'error'),
  })
  const notice = useMutation({
    mutationFn: (text: string | null) => text === null ? teacherPanelApi.clearNotice(token) : teacherPanelApi.notice(token, text),
    onSuccess: async (_, text) => { setTextTask(null); await refresh(); showToast(text === null ? '공지를 내렸습니다. 이미 뜬 창은 학생이 닫을 때까지 남습니다.' : '공지를 보냈습니다. 30초 안에 학생 PC에 뜹니다.') },
    onError: (error) => showToast(errorText(error, '공지를 보내지 못했습니다.'), 'error'),
  })
  const answer = useMutation({
    mutationFn: ({ id, text, done }: { id: number; text: string; done: boolean }) => teacherPanelApi.reply(token, id, text, done),
    onSuccess: async () => { setTextTask(null); await refresh(); showToast('답변을 저장했습니다. 학생 PC 문의센터에서 볼 수 있습니다.') },
    onError: (error) => showToast(errorText(error, '답변을 저장하지 못했습니다.'), 'error'),
  })
  const finish = useMutation({
    mutationFn: (id: number) => teacherPanelApi.setStatus(token, id, 'DONE'),
    onSuccess: async () => { await refresh(); showToast('처리 완료로 바꿨습니다.') },
    onError: (error) => showToast(errorText(error, '처리 상태를 바꾸지 못했습니다.'), 'error'),
  })

  const room = state.data
  if (!room) {
    return <main className="teacher-page"><section className="content-section">
      {state.isError ? <PageError message={errorText(state.error, '강의실 상태를 불러오지 못했습니다.')} onRetry={() => void state.refetch()} /> : <PageLoading />}
    </section></main>
  }
  const locked = room.pcs.filter((pc) => pc.aiLocked).length
  const offline = room.pcs.filter((pc) => pc.status?.toUpperCase() === 'OFFLINE').length
  const dialog = pending ? toggleDialogCopy(room.name, pending.field, pending.enabled) : null
  const powerCopy = powerAction?.pc
    ? { title: `${powerAction.pc.pcName || powerAction.pc.macAddress} ${SINGLE_POWER_COPY[powerAction.action].label}`, ...SINGLE_POWER_COPY[powerAction.action] }
    : powerAction ? POWER_COPY[powerAction.action] : null
  const switchCard = (field: TeacherSwitch, label: string, chips: StatusChip[] = []) => <div className="teacher-switch">
    <strong>{label}</strong>
    <span className={`status-badge ${room[field] ? 'online' : 'offline'}`}>{room[field] ? '켜짐' : '꺼짐'}</span>
    {chips.map((chip) => <span key={chip.label} className={`status-badge ${chip.tone}`}>{chip.label}</span>)}
    <label className="switch"><input type="checkbox" checked={Boolean(room[field])} disabled={toggle.isPending} onChange={(event) => setPending({ field, enabled: event.target.checked })} aria-label={label} /><span /></label>
  </div>

  return <main className="teacher-page">
    <section className="content-section">
      <header className="page-header"><div><h1>{room.name} 시험 감독</h1><p>학생 PC를 클릭하면 크게 보고, 제어 허용을 누르면 직접 조작하거나 그 PC만 재부팅·끄기 할 수 있습니다. 상태와 기록은 3초마다 갱신됩니다.{offline > 0 && ` 꺼져 있거나 응답하지 않는 PC ${offline}대.`}</p></div></header>
      <div className="teacher-controls">
        {switchCard('aiActivityEnabled', 'AI 사용 감지')}
        {switchCard('internetLockdownEnabled', '인터넷 차단', lockdownSummary(room.internetLockdownEnabled, stateCounts(room, 'lockdownState')))}
        {switchCard('usbBlockEnabled', 'USB 차단', lockdownSummary(room.usbBlockEnabled, stateCounts(room, 'usbBlockState')))}
        <div className="teacher-switch">
          <strong>AI 잠금</strong>
          <span className={`status-badge ${locked ? 'offline' : 'online'}`}>{locked ? `${locked}대 잠김` : '없음'}</span>
          <button className="button secondary compact" disabled={!locked || release.isPending} onClick={() => setConfirmRelease(true)}>전체 해제</button>
        </div>
        <div className="teacher-switch">
          <strong>학생 화면 잠금</strong>
          <span className={`status-badge ${room.screen?.locked ? 'offline' : 'online'}`}>{room.screen?.locked ? '잠김' : '풀림'}</span>
          {room.screen?.locked
            ? <button className="button secondary compact" disabled={screenLock.isPending} onClick={() => screenLock.mutate({ locked: false })}><Unlock size={13} />풀기</button>
            : <button className="button secondary compact" disabled={screenLock.isPending} onClick={() => setTextTask({ kind: 'lock' })}><LockKeyhole size={13} />잠그기</button>}
        </div>
        <div className="teacher-switch">
          <strong>공지</strong>
          {room.screen?.noticeText ? <span className="status-badge online" title={room.screen.noticeText}>보내는 중</span> : <span className="status-badge offline">없음</span>}
          <button className="button secondary compact" disabled={notice.isPending} onClick={() => setTextTask({ kind: 'notice' })}><Megaphone size={13} />공지 보내기</button>
          {room.screen?.noticeText && <button className="button secondary compact" disabled={notice.isPending} onClick={() => notice.mutate(null)}>내리기</button>}
        </div>
        <div className="teacher-switch">
          <strong>학생 PC 전원</strong>
          <div className="teacher-power">
            <button className="button secondary compact" disabled={power.isPending} onClick={() => setPowerAction({ action: 'WOL' })}><Power size={13} />전체 켜기</button>
            <button className="button secondary compact" disabled={power.isPending} onClick={() => setPowerAction({ action: 'REBOOT' })}><RotateCw size={13} />전체 재부팅</button>
            <button className="button danger compact" disabled={power.isPending} onClick={() => setPowerAction({ action: 'SHUTDOWN' })}><Power size={13} />전체 끄기</button>
          </div>
        </div>
      </div>
      <div className="teacher-body">
        <TeacherScreens token={token} room={room} releasing={release.isPending} onRelease={(macAddress) => release.mutate(macAddress)} powering={power.isPending} onPower={(action, pc) => setPowerAction({ action, pc })} />
        <TeacherRecords records={room.records} detecting={room.aiActivityEnabled} requests={room.requests || []} busy={finish.isPending}
          onReply={(request) => setTextTask({ kind: 'reply', request })} onDone={(request) => finish.mutate(request.id)} onView={setViewing} />
      </div>
    </section>
    <ConfirmDialog open={confirmRelease} title="전체 잠금 해제" description={`잠긴 PC ${locked}대를 모두 해제합니다. AI 사이트 탭이나 프로그램이 남은 PC는 다시 잠길 수 있습니다.`} confirmLabel="해제하기" busy={release.isPending} onCancel={() => setConfirmRelease(false)} onConfirm={() => release.mutate(undefined)} />
    <ConfirmDialog open={Boolean(powerAction)} title={powerCopy?.title || ''} description={powerCopy?.description || ''} confirmLabel={powerCopy?.label || '확인'} danger={powerAction ? powerAction.action !== 'WOL' : false} busy={power.isPending} onCancel={() => setPowerAction(null)} onConfirm={() => powerAction && power.mutate(powerAction)} />
    {textTask?.kind === 'lock' && <TextDialog title="학생 PC 화면 잠금" description="학생 PC 화면을 모두 가리고 키보드를 막습니다. 교수PC는 잠기지 않습니다. 풀기를 누를 때까지 유지됩니다." label="잠금 화면 안내 (비워 두면 기본 안내)" placeholder="예: 시험지를 받을 때까지 기다려 주세요." maxLength={200} optional confirmLabel="잠그기" busy={screenLock.isPending} onClose={() => setTextTask(null)} onSave={(text) => screenLock.mutate({ locked: true, message: text })} />}
    {textTask?.kind === 'notice' && <TextDialog title="학생 PC 공지" description="학생 PC 화면 가운데에 공지 창을 한 번 띄웁니다. 10분 안에 켜진 PC에도 뜹니다." label="공지 내용" placeholder="예: 시험 시작 5분 전입니다. 휴대폰을 가방에 넣어 주세요." maxLength={500} confirmLabel="보내기" busy={notice.isPending} onClose={() => setTextTask(null)} onSave={(text) => notice.mutate(text)} />}
    {textTask?.kind === 'reply' && <TextDialog title="문의 답변" description={`${textTask.request.pcName || textTask.request.macAddress} · ${textTask.request.categoryLabel} · ${textTask.request.message}`} label="답변" placeholder="학생 PC의 문의센터에 그대로 보입니다." initial={textTask.request.reply || ''} maxLength={1000} confirmLabel="답변 저장" doneOption busy={answer.isPending} onClose={() => setTextTask(null)} onSave={(text, done) => answer.mutate({ id: textTask.request.id, text, done })} />}
    {viewing && <ScreenshotDialog title={`${room.name} · ${viewing.pcName || viewing.macAddress}`} load={loadScreenshot} onClose={() => setViewing(null)} />}
    <ConfirmDialog open={Boolean(pending)} title={dialog?.title || ''} description={dialog?.description || ''} confirmLabel={dialog?.confirmLabel || '확인'} danger={Boolean(pending?.enabled)} busy={toggle.isPending} onCancel={() => setPending(null)} onConfirm={() => pending && toggle.mutate(pending)} />
  </main>
}

/** 켜져 있는 학생 PC가 보고한 정책 적용 상태를 센다. */
function stateCounts(room: TeacherPanelState, key: 'lockdownState' | 'usbBlockState') {
  const counts: Record<string, number> = {}
  for (const pc of room.pcs) {
    if (pc.status?.toUpperCase() !== 'ONLINE') continue
    const state = pc[key] || 'UNKNOWN'
    counts[state] = (counts[state] || 0) + 1
  }
  return counts
}

/** 좌석 아래에 보일 경고: 시험 정책 적용 실패와 처리 전 문의·고장 접수. */
function seatWarnings(pc: TeacherPanelState['pcs'][number], requests: number) {
  const warnings: string[] = []
  if (pc.lockdownState === 'FAILED') warnings.push(`인터넷 차단 실패${pc.lockdownDetail ? ` · ${lockdownDetailLabel(pc.lockdownDetail)}` : ''}`)
  if (pc.usbBlockState === 'FAILED') warnings.push(`USB 차단 실패${pc.usbBlockDetail ? ` · ${lockdownDetailLabel(pc.usbBlockDetail)}` : ''}`)
  if (requests > 0) warnings.push(`문의·고장 ${requests}건`)
  return warnings
}

function TeacherScreens({ token, room, releasing, onRelease, powering, onPower }: {
  token: string
  room: TeacherPanelState
  releasing: boolean
  onRelease: (macAddress: string) => void
  powering: boolean
  onPower: (action: TeacherPowerAction, pc: { macAddress: string; pcName?: string | null }) => void
}) {
  const sessions = useMemo(() => teacherScreenSessions(token), [token])
  const pcs = useMemo(() => screenWallPcs(room.pcs.map((pc) => ({ ...pc, role: 'STUDENT' }) as unknown as PcStatus)), [room.pcs])
  const lockedMacs = new Set(room.pcs.filter((pc) => pc.aiLocked).map((pc) => pc.macAddress))
  const examByMac = new Map(room.pcs.map((pc) => [pc.macAddress, pc]))
  const requestsByMac = new Map<string, number>()
  for (const request of room.requests || []) requestsByMac.set(request.macAddress, (requestsByMac.get(request.macAddress) || 0) + 1)
  const [visible, setVisible] = useState(() => document.visibilityState !== 'hidden')
  const [startCount, setStartCount] = useState(SCREEN_WALL_BATCH_SIZE)
  const sessionIdsRef = useRef(new Map<string, string>())
  const [failed, setFailed] = useState<ReadonlySet<string>>(new Set())
  const [selectedPc, setSelectedPc] = useState<PcStatus | null>(null)
  // 값이 바뀐 PC의 타일만 새로 만들어 다시 연결한다.
  const [attempts, setAttempts] = useState<Record<string, number>>({})
  const onStateChange = useCallback((macAddress: string, tileState: string) => {
    setFailed((current) => {
      if (current.has(macAddress) === (tileState === 'failed')) return current
      const next = new Set(current)
      if (tileState === 'failed') next.add(macAddress)
      else next.delete(macAddress)
      return next
    })
  }, [])
  const retryFailed = () => {
    setAttempts((current) => {
      const next = { ...current }
      for (const macAddress of failed) next[macAddress] = (next[macAddress] || 0) + 1
      return next
    })
    setFailed(new Set())
  }
  // 실패하지 않았지만 멈춘 타일까지 포함해 전체를 처음부터 다시 연결한다. 40대에 한꺼번에 붙지 않도록 묶음 시작도 다시 한다.
  const reconnectAll = () => {
    setAttempts((current) => {
      const next = { ...current }
      for (const pc of pcs) next[pc.macAddress] = (next[pc.macAddress] || 0) + 1
      return next
    })
    setFailed(new Set())
    setStartCount(SCREEN_WALL_BATCH_SIZE)
  }
  const onSessionChange = useCallback((macAddress: string, sessionId: string | null) => {
    if (sessionId) sessionIdsRef.current.set(macAddress, sessionId)
    else sessionIdsRef.current.delete(macAddress)
  }, [])

  useEffect(() => {
    const onVisibilityChange = () => setVisible(document.visibilityState !== 'hidden')
    const onPageHide = () => closeTeacherScreensOnPageExit([...sessionIdsRef.current.values()], token)
    document.addEventListener('visibilitychange', onVisibilityChange)
    window.addEventListener('pagehide', onPageHide)
    return () => {
      document.removeEventListener('visibilitychange', onVisibilityChange)
      window.removeEventListener('pagehide', onPageHide)
    }
  }, [token])

  // 한꺼번에 40대에 연결하지 않고 나눠서 시작한다.
  useEffect(() => {
    if (!visible || startCount >= pcs.length) return
    const timer = window.setTimeout(() => setStartCount((current) => nextScreenWallStartCount(current, pcs.length)), SCREEN_WALL_BATCH_INTERVAL_MS)
    return () => window.clearTimeout(timer)
  }, [visible, startCount, pcs.length])

  if (!pcs.length) return <p className="teacher-reopen">이 강의실에 등록된 학생 PC가 없습니다.</p>
  return <div>
    <div className={failed.size > 0 ? 'teacher-retry failed' : 'teacher-retry'}>
      <span>{failed.size > 0 ? `화면 연결에 실패한 PC ${failed.size}대` : `학생 화면 ${pcs.length}대`}</span>
      {failed.size > 0 && <button type="button" className="button secondary compact" onClick={retryFailed}><RefreshCw size={13} />실패한 PC만 다시 연결</button>}
      <button type="button" className="button secondary compact" onClick={reconnectAll}><RefreshCw size={13} />전체 다시 연결</button>
    </div>
    <div className="teacher-screens">
    {pcs.map((pc, index) => {
      const exam = examByMac.get(pc.macAddress)
      const warnings = exam ? seatWarnings(exam, requestsByMac.get(pc.macAddress) || 0) : []
      const online = canStartScreenWallPc(pc)
      return <div key={`${pc.macAddress}-${attempts[pc.macAddress] || 0}`} className={`teacher-seat${lockedMacs.has(pc.macAddress) ? ' ai-locked' : ''}`}>
        <ScreenWallTile pc={pc} sessions={sessions} enabled={visible && index < startCount && online} onStateChange={onStateChange} onSessionChange={onSessionChange} onSelect={setSelectedPc} />
        {lockedMacs.has(pc.macAddress) && <div className="teacher-seat-lock"><span>AI 잠금</span><button className="button danger compact" disabled={releasing} onClick={(event) => { event.stopPropagation(); onRelease(pc.macAddress) }} aria-label={`${pc.pcName} 잠금 해제`}>잠금 해제</button></div>}
        {warnings.map((warning) => <div key={warning} className="teacher-seat-warning" title={warning}>{warning}</div>)}
        {pc.status?.toUpperCase() === 'OFFLINE' && <div className="teacher-seat-off"><span>꺼짐</span><button className="button secondary compact" disabled={powering} onClick={() => onPower('WOL', pc)} aria-label={`${pc.pcName} 켜기`}><Power size={12} />켜기</button></div>}
      </div>
    })}
    </div>
    {selectedPc && (
      <RemoteControlDialog
        pc={{ ...selectedPc, groupName: room.name }}
        startViewOnly
        sessions={sessions}
        onPageExitClose={(sessionId) => closeTeacherScreensOnPageExit([sessionId], token)}
        onAllowControl={(sessionId) => void teacherPanelApi.allowControl(token, sessionId).catch(() => undefined)}
        headerActions={<>
          {lockedMacs.has(selectedPc.macAddress) && <button className="button danger compact" disabled={releasing} onClick={() => onRelease(selectedPc.macAddress)}>잠금 해제</button>}
          <button className="button secondary compact" disabled={powering} onClick={() => onPower('REBOOT', selectedPc)}><RotateCw size={13} />재부팅</button>
          <button className="button danger compact" disabled={powering} onClick={() => onPower('SHUTDOWN', selectedPc)}><Power size={13} />끄기</button>
        </>}
        onClose={() => setSelectedPc(null)}
      />
    )}
  </div>
}

function TextDialog({ title, description, label, placeholder, initial = '', maxLength, optional = false, doneOption = false, confirmLabel, busy, onClose, onSave }: {
  title: string
  description: string
  label: string
  placeholder: string
  initial?: string
  maxLength: number
  optional?: boolean
  doneOption?: boolean
  confirmLabel: string
  busy: boolean
  onClose: () => void
  onSave: (text: string, done: boolean) => void
}) {
  const [text, setText] = useState(initial)
  const [done, setDone] = useState(true)
  const dialogRef = useDialogFocus<HTMLFormElement>(onClose, busy)
  const ready = optional || Boolean(text.trim())
  return <div className="modal-backdrop" role="presentation"><form ref={dialogRef} className="form-dialog" role="dialog" aria-modal="true" aria-labelledby="teacher-text-title" tabIndex={-1} onSubmit={(event) => { event.preventDefault(); if (ready && !busy) onSave(text.trim(), done) }}>
    <button type="button" className="icon-button modal-close" onClick={onClose} disabled={busy} aria-label="닫기"><X size={18} /></button>
    <h2 id="teacher-text-title">{title}</h2><p>{description}</p>
    <label className="field-label">{label}<textarea value={text} onChange={(event) => setText(event.target.value)} maxLength={maxLength} rows={4} autoFocus placeholder={placeholder} /></label>
    {doneOption && <label className="help-check"><input type="checkbox" checked={done} onChange={(event) => setDone(event.target.checked)} />답변하면서 처리 완료로 표시</label>}
    <div className="modal-actions"><button type="button" className="button secondary" onClick={onClose} disabled={busy}>취소</button><button className="button primary" disabled={!ready || busy}>{busy ? '저장 중' : confirmLabel}</button></div>
  </form></div>
}

function TeacherRecords({ records, detecting, requests, busy, onReply, onDone, onView }: {
  records: TeacherRecord[]
  detecting: boolean
  requests: HelpRequest[]
  busy: boolean
  onReply: (request: HelpRequest) => void
  onDone: (request: HelpRequest) => void
  onView: (request: HelpRequest) => void
}) {
  return <aside className="teacher-records" aria-label="검색·감지 기록">
    {requests.length > 0 && <section className="teacher-requests" aria-label="문의·고장 접수">
      <header><h2>문의·고장 접수 {requests.length}건</h2><p>학생 신고와 자동 감지 중 아직 처리 전인 것</p></header>
      <ol>{requests.map((request) => <li key={request.id}>
        <div><strong>{request.pcName || request.macAddress}</strong><time>{request.createdAt.slice(11, 16)}</time></div>
        {(request.studentNo || request.studentName) && <span className="help-student">{[request.studentNo, request.studentName].filter(Boolean).join(' ')}</span>}
        <p>{request.source === 'AUTO' ? '자동 감지' : request.categoryLabel} · {request.message}</p>
        {request.reply && <p className="help-reply">답변 · {request.reply}</p>}
        <div className="teacher-request-actions">
          {request.hasScreenshot && <button type="button" className="help-shot-button" onClick={() => onView(request)}><ImageIcon size={12} />화면 보기</button>}
          {request.source === 'STUDENT' && <button type="button" className="button secondary compact" disabled={busy} onClick={() => onReply(request)}><MessageSquareReply size={13} />{request.reply ? '답변 수정' : '답변'}</button>}
          <button type="button" className="button secondary compact" disabled={busy} onClick={() => onDone(request)}><Check size={13} />처리 완료</button>
        </div>
      </li>)}</ol>
    </section>}
    <header><h2>검색·감지 기록</h2><p>{detecting ? '오늘 기록, 최근 100건' : 'AI 사용 감지를 켜야 새 기록이 쌓입니다.'}</p></header>
    {!records.length ? <p className="teacher-reopen">아직 기록이 없습니다.</p> : <ol>{records.map((record) => <li key={record.id} className={record.type === 'SEARCH_QUERY' ? '' : 'detected'}>
      <div><strong>{record.pcName}</strong><time>{record.observedAt.slice(11, 19)}</time></div>
      <p>{record.type === 'SEARCH_QUERY' ? '검색' : record.type === 'LOCAL_AI_PROCESS' ? 'AI 프로그램' : 'AI 사이트'} · {record.text || '-'}</p>
    </li>)}</ol>}
  </aside>
}
