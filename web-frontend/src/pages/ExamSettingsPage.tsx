import { useEffect, useMemo, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useSearchParams } from 'react-router-dom'
import { Bot, CalendarDays, ChevronRight, Globe, KeyRound, MessageSquareWarning, RefreshCw, RotateCcw, Save } from 'lucide-react'
import { useAuth } from '../auth/AuthProvider'
import { ConfirmDialog } from '../components/ui/ConfirmDialog'
import { EmptyState, PageError, PageLoading } from '../components/ui/PageState'
import { useToast } from '../components/ui/ToastProvider'
import { aiActivityApi } from '../features/aiActivity/api'
import { examApi, type ClassroomExamSummary, type ClassroomExamUpdate } from '../features/exam/api'
import {
  eventReason,
  eventStatus,
  lockdownDetailLabel,
  lockdownStateLabel,
  lockdownStateTone,
  lockdownSummary,
  parseLines,
  toggleDialogCopy,
} from '../features/exam/model'
import { formatDateTime } from '../features/files/model'

type Tab = 'rooms' | 'policy' | 'events'
type PendingToggle = { room: ClassroomExamSummary; field: keyof ClassroomExamUpdate; enabled: boolean }

const errorText = (error: unknown, fallback: string) => error instanceof Error ? error.message : fallback

export function ExamSettingsPage() {
  const { hasPermission } = useAuth()
  const canViewEvents = hasPermission('AI_ACTIVITY_VIEW')
  const queryClient = useQueryClient()
  const [searchParams, setSearchParams] = useSearchParams()
  const requested = searchParams.get('tab')
  const tab: Tab = requested === 'policy' ? 'policy' : requested === 'events' && canViewEvents ? 'events' : 'rooms'
  const selectTab = (next: Tab) => setSearchParams(next === 'rooms' ? {} : { tab: next }, { replace: true })

  return <section className="content-section">
    <header className="page-header"><div><h1>시험 설정</h1><p>강의실별 시험 모드(AI 사용 감지·인터넷 차단)와 차단 정책, 감지 기록을 관리합니다.</p></div><button className="icon-button bordered" onClick={() => void queryClient.invalidateQueries({ queryKey: ['exam'] })} aria-label="새로고침"><RefreshCw size={17} /></button></header>
    <div className="page-tabs" role="tablist"><button className={tab === 'rooms' ? 'active' : ''} onClick={() => selectTab('rooms')}>강의실 제어</button><button className={tab === 'policy' ? 'active' : ''} onClick={() => selectTab('policy')}>차단 정책</button>{canViewEvents && <button className={tab === 'events' ? 'active' : ''} onClick={() => selectTab('events')}>감지 기록</button>}</div>
    {tab === 'rooms' && <ExamRoomsTab />}
    {tab === 'policy' && <ExamPolicyTab />}
    {tab === 'events' && <ExamEventsTab />}
  </section>
}

function ExamRoomsTab() {
  const { hasPermission } = useAuth()
  const canEdit = hasPermission('AI_POLICY_EDIT')
  const canRelease = hasPermission('AI_LOCK_RELEASE')
  const { showToast } = useToast()
  const queryClient = useQueryClient()
  const [releaseRoom, setReleaseRoom] = useState<ClassroomExamSummary | null>(null)
  const [selectedId, setSelectedId] = useState<number | null>(null)
  const [pending, setPending] = useState<PendingToggle | null>(null)
  const rooms = useQuery({ queryKey: ['exam', 'classrooms'], queryFn: examApi.classrooms, refetchInterval: 10_000 })
  const selected = rooms.data?.find((room) => room.groupId === selectedId) || null
  const pcs = useQuery({ queryKey: ['exam', 'pcs', selectedId], queryFn: () => examApi.pcs(selectedId!), enabled: selectedId != null, refetchInterval: 10_000 })
  const toggle = useMutation({
    mutationFn: ({ room, field, enabled }: PendingToggle) => examApi.updateClassroom(room.groupId, { [field]: enabled }),
    onSuccess: async (_, { room, field, enabled }) => {
      setPending(null)
      await queryClient.invalidateQueries({ queryKey: ['exam'] })
      showToast(`${room.name} ${{ aiActivityEnabled: 'AI 사용 감지', internetLockdownEnabled: '인터넷 차단', usbBlockEnabled: 'USB 차단', teacherResetEnabled: '교수PC 초기화' }[field]}을(를) ${enabled ? '켰습니다' : '껐습니다'}.`)
    },
    onError: (error) => showToast(errorText(error, '설정을 저장하지 못했습니다.'), 'error'),
  })

  const release = useMutation({
    mutationFn: ({ groupId, macAddress }: { groupId: number; macAddress?: string }) => aiActivityApi.releaseClassroom(groupId, macAddress),
    onSuccess: async ({ released }) => {
      setReleaseRoom(null)
      await queryClient.invalidateQueries({ queryKey: ['exam'] })
      showToast(`${released}대의 잠금 해제를 요청했습니다. PC가 다음 하트비트에서 해제합니다.`)
    },
    onError: (error) => showToast(errorText(error, '잠금을 해제하지 못했습니다.'), 'error'),
  })

  if (rooms.isLoading) return <PageLoading />
  if (rooms.isError) return <PageError message={errorText(rooms.error, '강의실 목록을 불러오지 못했습니다.')} onRetry={() => void rooms.refetch()} />
  if (!rooms.data?.length) return <EmptyState message="등록된 강의실이 없습니다." />

  const switchCell = (room: ClassroomExamSummary, field: keyof ClassroomExamUpdate, label: string) => {
    const enabled = Boolean(room[field])
    if (!canEdit) return <span className={`status-badge ${enabled ? 'online' : 'offline'}`}>{enabled ? '켜짐' : '꺼짐'}</span>
    return <label className="switch" onClick={(event) => event.stopPropagation()}><input type="checkbox" checked={enabled} disabled={toggle.isPending} onChange={(event) => setPending({ room, field, enabled: event.target.checked })} aria-label={`${room.name} ${label}`} /><span /></label>
  }
  const dialog = pending ? toggleDialogCopy(pending.room.name, pending.field, pending.enabled) : null

  return <>
    <div className="table-scroll"><table className="data-table"><thead><tr><th>강의실</th><th>학생 PC (온라인/전체)</th><th>AI 사용 감지</th><th>인터넷 차단</th><th>인터넷 적용 현황</th><th>USB 차단</th><th>USB 적용 현황</th><th>AI 잠금</th><th>교수PC 초기화</th><th aria-label="상세" /></tr></thead><tbody>{rooms.data.map((room) => {
      const chips = lockdownSummary(room.internetLockdownEnabled, room.lockdownStates || {})
      const usbChips = lockdownSummary(room.usbBlockEnabled, room.usbBlockStates || {})
      return <tr key={room.groupId} onClick={() => setSelectedId(room.groupId)} aria-selected={room.groupId === selectedId}>
        <td><strong>{room.name}</strong></td>
        <td>{room.onlinePcs} / {room.studentPcs}대</td>
        <td>{switchCell(room, 'aiActivityEnabled', 'AI 사용 감지')}</td>
        <td>{switchCell(room, 'internetLockdownEnabled', '인터넷 차단')}</td>
        <td>{chips.length ? <div className="exam-chips">{chips.map((chip) => <span key={chip.label} className={`status-badge ${chip.tone}`}>{chip.label}</span>)}</div> : '-'}</td>
        <td>{switchCell(room, 'usbBlockEnabled', 'USB 차단')}</td>
        <td>{usbChips.length ? <div className="exam-chips">{usbChips.map((chip) => <span key={chip.label} className={`status-badge ${chip.tone}`}>{chip.label}</span>)}</div> : '-'}</td>
        <td>{room.aiLockedPcs ? <div className="row-actions"><span className="status-badge offline">{room.aiLockedPcs}대 잠김</span>{canRelease && <button className="button secondary" disabled={release.isPending} onClick={(event) => { event.stopPropagation(); setReleaseRoom(room) }} aria-label={`${room.name} 전체 잠금 해제`}>전체 해제</button>}</div> : '-'}</td>
        <td>{switchCell(room, 'teacherResetEnabled', '교수PC 초기화')}</td>
        <td><div className="row-actions"><button className="icon-button bordered" onClick={(event) => { event.stopPropagation(); setSelectedId(room.groupId) }} aria-label={`${room.name} PC별 상태 보기`}><ChevronRight size={15} /></button></div></td>
      </tr>
    })}</tbody></table></div>

    {selected && <>
      <div className="section-toolbar"><div><h2>{selected.name} PC별 적용 상태</h2><p>교사 PC는 시험 정책 대상에서 제외됩니다. 상태는 10초마다 갱신됩니다.</p></div></div>
      {pcs.isLoading ? <PageLoading /> : pcs.isError ? <PageError message={errorText(pcs.error, 'PC 상태를 불러오지 못했습니다.')} onRetry={() => void pcs.refetch()} /> : !(pcs.data || []).length ? <EmptyState message="이 강의실에 등록된 학생 PC가 없습니다." /> : <div className="table-scroll"><table className="data-table"><thead><tr><th>PC</th><th>IP 주소</th><th>연결</th><th>인터넷 차단</th><th>인터넷 상세</th><th>USB 차단</th><th>USB 상세</th><th>AI 잠금</th></tr></thead><tbody>{pcs.data?.map((pc) => <tr key={pc.macAddress}>
        <td><strong>{pc.pcName || pc.macAddress}</strong></td>
        <td>{pc.ipAddress || '-'}</td>
        <td><span className={`status-badge ${pc.status === 'ONLINE' ? 'online' : 'offline'}`}>{pc.status === 'ONLINE' ? '온라인' : '오프라인'}</span></td>
        <td><span className={`status-badge ${lockdownStateTone(pc.lockdownState)}`}>{lockdownStateLabel(pc.lockdownState)}</span></td>
        <td>{lockdownDetailLabel(pc.lockdownDetail) || '-'}</td>
        <td><span className={`status-badge ${lockdownStateTone(pc.usbBlockState)}`}>{lockdownStateLabel(pc.usbBlockState)}</span></td>
        <td>{lockdownDetailLabel(pc.usbBlockDetail) || '-'}</td>
        <td>{pc.aiLocked ? <div className="row-actions"><span className="status-badge offline">잠김</span>{canRelease && <button className="button secondary" disabled={release.isPending} onClick={() => release.mutate({ groupId: selected.groupId, macAddress: pc.macAddress })} aria-label={`${pc.pcName || pc.macAddress} 잠금 해제`}>잠금 해제</button>}</div> : '-'}</td>
      </tr>)}</tbody></table></div>}
    </>}

    <ConfirmDialog open={Boolean(releaseRoom)} title={`${releaseRoom?.name} 전체 잠금 해제`} description={`잠긴 PC ${releaseRoom?.aiLockedPcs}대를 모두 해제합니다. AI 사용 감지가 켜져 있으면 AI 사이트 탭이나 프로그램이 남은 PC는 다시 잠길 수 있습니다.`} confirmLabel="전체 해제" busy={release.isPending} onCancel={() => setReleaseRoom(null)} onConfirm={() => releaseRoom && release.mutate({ groupId: releaseRoom.groupId })} />
    <ConfirmDialog open={Boolean(pending)} title={dialog?.title || ''} description={dialog?.description || ''} confirmLabel={dialog?.confirmLabel || '확인'} danger={Boolean(pending?.enabled)} busy={toggle.isPending} onCancel={() => setPending(null)} onConfirm={() => pending && toggle.mutate(pending)} />
  </>
}

function ExamPolicyTab() {
  const { hasPermission } = useAuth()
  const canEdit = hasPermission('AI_POLICY_EDIT')
  const { showToast } = useToast()
  const queryClient = useQueryClient()
  const policy = useQuery({ queryKey: ['exam', 'policy'], queryFn: examApi.policy })
  const [domains, setDomains] = useState('')
  const [processes, setProcesses] = useState('')
  const [urls, setUrls] = useState('')
  const [addresses, setAddresses] = useState('')
  const [warningTitle, setWarningTitle] = useState('')
  const [warningMessage, setWarningMessage] = useState('')

  const resetDraft = () => {
    if (!policy.data) return
    setDomains(policy.data.blockedDomains.join('\n'))
    setProcesses(policy.data.blockedProcesses.join('\n'))
    setUrls(policy.data.blockedUrls.join('\n'))
    setAddresses(policy.data.allowedAddresses.join('\n'))
    setWarningTitle(policy.data.warningTitle)
    setWarningMessage(policy.data.warningMessage)
  }
  // 서버 정책이 새로 저장될 때만 편집 중인 값을 덮어쓴다.
  useEffect(resetDraft, [policy.data?.version, policy.data?.updatedAt])

  const save = useMutation({
    mutationFn: () => examApi.savePolicy({
      blockedDomains: parseLines(domains),
      blockedProcesses: parseLines(processes),
      blockedUrls: parseLines(urls),
      allowedAddresses: parseLines(addresses),
      warningTitle,
      warningMessage,
    }),
    onSuccess: async () => { await queryClient.invalidateQueries({ queryKey: ['exam', 'policy'] }); showToast('차단 정책을 저장했습니다. 다음 하트비트부터 PC에 반영됩니다.') },
    onError: (error) => showToast(errorText(error, '차단 정책을 저장하지 못했습니다.'), 'error'),
  })

  if (policy.isLoading) return <PageLoading />
  if (policy.isError) return <PageError message={errorText(policy.error, '차단 정책을 불러오지 못했습니다.')} onRetry={() => void policy.refetch()} />

  return <>
    <div className="settings-stack">
      <section className="settings-section"><header><span className="summary-icon"><Bot size={19} /></span><div><h2>AI 사용 감지 대상</h2><p>모든 강의실이 같은 목록을 사용합니다. 한 줄에 하나씩 입력하세요.</p></div></header>
        <div className="command-form-grid">
          <label className="command-form-field">차단 사이트 (도메인, 하위 도메인 포함)<textarea value={domains} onChange={(event) => setDomains(event.target.value)} readOnly={!canEdit} rows={8} placeholder="chatgpt.com" /></label>
          <label className="command-form-field">차단 프로그램 (실행 파일 이름)<textarea value={processes} onChange={(event) => setProcesses(event.target.value)} readOnly={!canEdit} rows={8} placeholder="ollama.exe" /></label>
          <label className="command-form-field full">차단 주소 (도메인으로 막을 수 없는 주소)<textarea value={urls} onChange={(event) => setUrls(event.target.value)} readOnly={!canEdit} rows={4} placeholder="google.com/search@udm=50" /></label>
          <p className="exam-policy-meta full">형식은 <code>주소/경로@조건</code>입니다. 예: <code>google.com/search@udm=50</code>은 구글 검색의 AI 모드만 막습니다. Chrome과 Edge는 접속 자체를 막고, 방문 기록에 남으면 감지로 기록합니다. 사이트 전체는 위 차단 사이트에 입력하세요.</p>
        </div>
      </section>
      <section className="settings-section"><header><span className="summary-icon"><Globe size={19} /></span><div><h2>인터넷 차단 예외 주소</h2><p>관제 서버, SCMATE 연결, DNS·DHCP, PC가 속한 내부망은 자동으로 허용됩니다. 추가로 열어 둘 IP 주소나 CIDR만 입력하세요.</p></div></header>
        <label className="command-form-field"><span className="sr-only">추가 허용 주소</span><textarea aria-label="추가 허용 주소" value={addresses} onChange={(event) => setAddresses(event.target.value)} readOnly={!canEdit} rows={4} placeholder={'10.20.0.15\n10.30.0.0/24'} /></label>
      </section>
      <section className="settings-section"><header><span className="summary-icon"><MessageSquareWarning size={19} /></span><div><h2>경고 화면 문구</h2><p>AI 사용이 감지된 PC의 잠금 화면에 표시됩니다.</p></div></header>
        <div className="command-form-grid">
          <label className="command-form-field full">제목<input value={warningTitle} onChange={(event) => setWarningTitle(event.target.value)} readOnly={!canEdit} maxLength={60} /></label>
          <label className="command-form-field full">안내 문구<textarea value={warningMessage} onChange={(event) => setWarningMessage(event.target.value)} readOnly={!canEdit} maxLength={300} rows={3} /></label>
        </div>
      </section>
      <TeacherPanelPasswordSection canEdit={canEdit} />
    </div>
    <div className="command-form-actions">
      <span className="exam-policy-meta">{policy.data?.updatedAt ? `마지막 저장 ${formatDateTime(policy.data.updatedAt)} · ${policy.data.updatedBy || '-'}` : '아직 저장한 적이 없어 기본 목록을 사용 중입니다.'}</span>
      {canEdit && <><button type="button" className="button secondary" onClick={resetDraft} disabled={save.isPending}><RotateCcw size={16} />되돌리기</button><button type="button" className="button primary" onClick={() => save.mutate()} disabled={save.isPending}><Save size={16} />{save.isPending ? '저장 중' : '저장'}</button></>}
    </div>
  </>
}

function TeacherPanelPasswordSection({ canEdit }: { canEdit: boolean }) {
  const { showToast } = useToast()
  const queryClient = useQueryClient()
  const [password, setPassword] = useState('')
  const status = useQuery({ queryKey: ['exam', 'teacher-panel'], queryFn: examApi.teacherPanel })
  const save = useMutation({
    mutationFn: () => examApi.setTeacherPanelPassword(password),
    onSuccess: async () => { setPassword(''); await queryClient.invalidateQueries({ queryKey: ['exam', 'teacher-panel'] }); showToast('감독창 비밀번호를 바꿨습니다. 열려 있던 감독창은 다시 입력해야 합니다.') },
    onError: (error) => showToast(errorText(error, '비밀번호를 저장하지 못했습니다.'), 'error'),
  })

  return <section className="settings-section"><header><span className="summary-icon"><KeyRound size={19} /></span><div><h2>교수PC 감독창 비밀번호</h2><p>{status.data?.passwordConfigured ? '설정되어 있습니다. 등록된 교수PC의 바탕화면 시험 감독 아이콘에서 사용합니다.' : '아직 설정하지 않아 감독창이 꺼져 있습니다. 설정하면 등록된 교수PC(MAC 등록 필요)에 아이콘이 생깁니다.'}</p></div></header>
    {canEdit && <form className="toolbar-actions" onSubmit={(event) => { event.preventDefault(); save.mutate() }}>
      <label className="toolbar-search"><KeyRound size={16} /><input type="password" value={password} onChange={(event) => setPassword(event.target.value)} aria-label="새 감독창 비밀번호" placeholder="새 비밀번호 (4자 이상)" autoComplete="new-password" maxLength={64} /></label>
      <button type="submit" className="button secondary" disabled={password.length < 4 || save.isPending}>비밀번호 저장</button>
    </form>}
  </section>
}

function ExamEventsTab() {
  const { hasPermission } = useAuth()
  const canRelease = hasPermission('AI_LOCK_RELEASE')
  const { showToast } = useToast()
  const queryClient = useQueryClient()
  const [groupId, setGroupId] = useState<number | null>(null)
  const [from, setFrom] = useState('')
  const [to, setTo] = useState('')
  const rooms = useQuery({ queryKey: ['exam', 'classrooms'], queryFn: examApi.classrooms })
  const range = useMemo(() => ({ from: from || undefined, to: to || undefined }), [from, to])
  const events = useQuery({ queryKey: ['exam', 'events', groupId, range], queryFn: () => aiActivityApi.events(groupId, range), refetchInterval: 15_000 })
  const release = useMutation({
    mutationFn: aiActivityApi.release,
    onSuccess: async () => { await queryClient.invalidateQueries({ queryKey: ['exam'] }); showToast('잠금 해제를 요청했습니다. PC가 다음 하트비트에서 해제합니다.') },
    onError: (error) => showToast(errorText(error, '잠금을 해제하지 못했습니다.'), 'error'),
  })

  if (rooms.isLoading) return <PageLoading />
  if (rooms.isError) return <PageError message={errorText(rooms.error, '강의실 목록을 불러오지 못했습니다.')} onRetry={() => void rooms.refetch()} />

  return <>
    <div className="section-toolbar"><div><h2>감지 기록</h2><p>사이트 도메인·프로그램 이름과 검색 주소에 포함된 검색어만 기록합니다. 페이지 내용이나 AI에 입력한 질문은 수집하지 않습니다.</p></div>
      <div className="toolbar-actions">
        <select value={groupId ?? ''} onChange={(event) => setGroupId(event.target.value ? Number(event.target.value) : null)} aria-label="강의실 선택"><option value="">전체 강의실</option>{rooms.data?.map((room) => <option key={room.groupId} value={room.groupId}>{room.name}</option>)}</select>
        <label className="toolbar-search"><CalendarDays size={16} /><input type="date" value={from} max={to || undefined} onChange={(event) => setFrom(event.target.value)} aria-label="시작일" /></label>
        <label className="toolbar-search"><CalendarDays size={16} /><input type="date" value={to} min={from || undefined} onChange={(event) => setTo(event.target.value)} aria-label="종료일" /></label>
      </div>
    </div>
    {events.isLoading ? <PageLoading /> : events.isError ? <PageError message={errorText(events.error, '감지 기록을 불러오지 못했습니다.')} onRetry={() => void events.refetch()} /> : !(events.data || []).length ? <EmptyState message="감지 기록이 없습니다." /> : <div className="table-scroll"><table className="data-table"><thead><tr><th>시각</th>{groupId == null && <th>강의실</th>}<th>PC</th><th>내용</th><th>검색어</th><th>상태</th><th aria-label="관리" /></tr></thead><tbody>{events.data?.map((event) => {
      const status = eventStatus(event)
      return <tr key={event.id}>
        <td>{formatDateTime(event.observedAt)}</td>
        {groupId == null && <td>{rooms.data?.find((room) => room.groupId === event.groupId)?.name || '-'}</td>}
        <td><strong>{event.hostname || event.macAddress}</strong></td>
        <td>{eventReason(event)}</td>
        <td>{event.searchTerm || '-'}</td>
        <td><span className={`status-badge ${status.tone}`}>{status.label}</span></td>
        <td><div className="row-actions">{event.lockActive && canRelease && <button className="button secondary" disabled={release.isPending} onClick={() => release.mutate(event.id)}>잠금 해제</button>}</div></td>
      </tr>
    })}</tbody></table></div>}
  </>
}
