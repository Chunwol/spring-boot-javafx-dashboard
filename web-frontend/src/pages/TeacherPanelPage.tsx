import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { LockKeyhole, Power, RefreshCw, RotateCw } from 'lucide-react'
import { ApiError } from '../api/client'
import { ConfirmDialog } from '../components/ui/ConfirmDialog'
import { PageError, PageLoading } from '../components/ui/PageState'
import { useToast } from '../components/ui/ToastProvider'
import type { ClassroomExamUpdate } from '../features/exam/api'
import { toggleDialogCopy } from '../features/exam/model'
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
  const [powerAction, setPowerAction] = useState<TeacherPowerAction | null>(null)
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
    mutationFn: (action: TeacherPowerAction) => teacherPanelApi.power(token, action),
    onSuccess: ({ queued }, action) => { setPowerAction(null); showToast(queued ? `${POWER_COPY[action].done} (${queued}건)` : '대상 PC가 없습니다.') },
    onError: (error) => showToast(errorText(error, '전원 명령을 보내지 못했습니다.'), 'error'),
  })

  const room = state.data
  if (!room) {
    return <main className="teacher-page"><section className="content-section">
      {state.isError ? <PageError message={errorText(state.error, '강의실 상태를 불러오지 못했습니다.')} onRetry={() => void state.refetch()} /> : <PageLoading />}
    </section></main>
  }
  const locked = room.pcs.filter((pc) => pc.aiLocked).length
  const dialog = pending ? toggleDialogCopy(room.name, pending.field, pending.enabled) : null
  const switchCard = (field: TeacherSwitch, label: string) => <div className="teacher-switch">
    <strong>{label}</strong>
    <span className={`status-badge ${room[field] ? 'online' : 'offline'}`}>{room[field] ? '켜짐' : '꺼짐'}</span>
    <label className="switch"><input type="checkbox" checked={Boolean(room[field])} disabled={toggle.isPending} onChange={(event) => setPending({ field, enabled: event.target.checked })} aria-label={label} /><span /></label>
  </div>

  return <main className="teacher-page">
    <section className="content-section">
      <header className="page-header"><div><h1>{room.name} 시험 감독</h1><p>화면은 보기 전용이며, 학생 PC를 클릭하면 크게 볼 수 있습니다. 상태와 기록은 3초마다 갱신됩니다.</p></div></header>
      <div className="teacher-controls">
        {switchCard('aiActivityEnabled', 'AI 사용 감지')}
        {switchCard('internetLockdownEnabled', '인터넷 차단')}
        {switchCard('usbBlockEnabled', 'USB 차단')}
        <div className="teacher-switch">
          <strong>AI 잠금</strong>
          <span className={`status-badge ${locked ? 'offline' : 'online'}`}>{locked ? `${locked}대 잠김` : '없음'}</span>
          <button className="button secondary compact" disabled={!locked || release.isPending} onClick={() => setConfirmRelease(true)}>전체 해제</button>
        </div>
        <div className="teacher-switch">
          <strong>학생 PC 전원</strong>
          <div className="teacher-power">
            <button className="button secondary compact" disabled={power.isPending} onClick={() => setPowerAction('WOL')}><Power size={13} />전체 켜기</button>
            <button className="button secondary compact" disabled={power.isPending} onClick={() => setPowerAction('REBOOT')}><RotateCw size={13} />전체 재부팅</button>
            <button className="button danger compact" disabled={power.isPending} onClick={() => setPowerAction('SHUTDOWN')}><Power size={13} />전체 끄기</button>
          </div>
        </div>
      </div>
      <div className="teacher-body">
        <TeacherScreens token={token} room={room} releasing={release.isPending} onRelease={(macAddress) => release.mutate(macAddress)} />
        <TeacherRecords records={room.records} detecting={room.aiActivityEnabled} />
      </div>
    </section>
    <ConfirmDialog open={confirmRelease} title="전체 잠금 해제" description={`잠긴 PC ${locked}대를 모두 해제합니다. AI 사이트 탭이나 프로그램이 남은 PC는 다시 잠길 수 있습니다.`} confirmLabel="해제하기" busy={release.isPending} onCancel={() => setConfirmRelease(false)} onConfirm={() => release.mutate(undefined)} />
    <ConfirmDialog open={Boolean(powerAction)} title={powerAction ? POWER_COPY[powerAction].title : ''} description={powerAction ? POWER_COPY[powerAction].description : ''} confirmLabel={powerAction ? POWER_COPY[powerAction].label : '확인'} danger={powerAction ? POWER_COPY[powerAction].danger : false} busy={power.isPending} onCancel={() => setPowerAction(null)} onConfirm={() => powerAction && power.mutate(powerAction)} />
    <ConfirmDialog open={Boolean(pending)} title={dialog?.title || ''} description={dialog?.description || ''} confirmLabel={dialog?.confirmLabel || '확인'} danger={Boolean(pending?.enabled)} busy={toggle.isPending} onCancel={() => setPending(null)} onConfirm={() => pending && toggle.mutate(pending)} />
  </main>
}

function TeacherScreens({ token, room, releasing, onRelease }: {
  token: string
  room: TeacherPanelState
  releasing: boolean
  onRelease: (macAddress: string) => void
}) {
  const sessions = useMemo(() => teacherScreenSessions(token), [token])
  const pcs = useMemo(() => screenWallPcs(room.pcs.map((pc) => ({ ...pc, role: 'STUDENT' }) as unknown as PcStatus)), [room.pcs])
  const lockedMacs = new Set(room.pcs.filter((pc) => pc.aiLocked).map((pc) => pc.macAddress))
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
    {pcs.map((pc, index) => <div key={`${pc.macAddress}-${attempts[pc.macAddress] || 0}`} className={`teacher-seat${lockedMacs.has(pc.macAddress) ? ' ai-locked' : ''}`}>
      <ScreenWallTile pc={pc} sessions={sessions} enabled={visible && index < startCount && canStartScreenWallPc(pc)} onStateChange={onStateChange} onSessionChange={onSessionChange} onSelect={setSelectedPc} />
      {lockedMacs.has(pc.macAddress) && <div className="teacher-seat-lock"><span>AI 잠금</span><button className="button danger compact" disabled={releasing} onClick={(event) => { event.stopPropagation(); onRelease(pc.macAddress) }} aria-label={`${pc.pcName} 잠금 해제`}>잠금 해제</button></div>}
    </div>)}
    </div>
    {selectedPc && (
      <RemoteControlDialog
        pc={{ ...selectedPc, groupName: room.name }}
        mode="view"
        sessions={sessions}
        onPageExitClose={(sessionId) => closeTeacherScreensOnPageExit([sessionId], token)}
        headerActions={lockedMacs.has(selectedPc.macAddress)
          ? <button className="button danger compact" disabled={releasing} onClick={() => onRelease(selectedPc.macAddress)}>잠금 해제</button>
          : undefined}
        onClose={() => setSelectedPc(null)}
      />
    )}
  </div>
}

function TeacherRecords({ records, detecting }: { records: TeacherRecord[]; detecting: boolean }) {
  return <aside className="teacher-records" aria-label="검색·감지 기록">
    <header><h2>검색·감지 기록</h2><p>{detecting ? '오늘 기록, 최근 100건' : 'AI 사용 감지를 켜야 새 기록이 쌓입니다.'}</p></header>
    {!records.length ? <p className="teacher-reopen">아직 기록이 없습니다.</p> : <ol>{records.map((record) => <li key={record.id} className={record.type === 'SEARCH_QUERY' ? '' : 'detected'}>
      <div><strong>{record.pcName}</strong><time>{record.observedAt.slice(11, 19)}</time></div>
      <p>{record.type === 'SEARCH_QUERY' ? '검색' : record.type === 'LOCAL_AI_PROCESS' ? 'AI 프로그램' : 'AI 사이트'} · {record.text || '-'}</p>
    </li>)}</ol>}
  </aside>
}
