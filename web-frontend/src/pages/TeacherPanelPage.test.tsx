import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../api/client'
import { TeacherPanelPage } from './TeacherPanelPage'

const mocks = vi.hoisted(() => ({ login: vi.fn(), state: vi.fn(), update: vi.fn(), release: vi.fn(), power: vi.fn(), allowControl: vi.fn(), screenLock: vi.fn(), notice: vi.fn(), clearNotice: vi.fn(), reply: vi.fn(), setStatus: vi.fn(), screenshot: vi.fn(), showToast: vi.fn() }))

vi.mock('../components/ui/ToastProvider', () => ({ useToast: () => ({ showToast: mocks.showToast }) }))
vi.mock('../features/teacherPanel/api', () => ({
  teacherPanelApi: { login: mocks.login, state: mocks.state, update: mocks.update, release: mocks.release, power: mocks.power, allowControl: mocks.allowControl, screenLock: mocks.screenLock, notice: mocks.notice, clearNotice: mocks.clearNotice, reply: mocks.reply, setStatus: mocks.setStatus, screenshot: mocks.screenshot },
  teacherScreenSessions: () => ({}),
  closeTeacherScreensOnPageExit: vi.fn(),
}))
vi.mock('../features/remoteControl/ClassroomScreenWall', () => ({
  ScreenWallTile: ({ pc, onStateChange, onSelect }: {
    pc: { pcName: string; macAddress: string }
    onStateChange: (mac: string, state: string) => void
    onSelect?: (pc: { pcName: string; macAddress: string }) => void
  }) => (
    <article>
      <button type="button" onClick={() => onStateChange(pc.macAddress, 'failed')}>{pc.pcName} 화면</button>
      <button type="button" onClick={() => onSelect?.(pc)}>{pc.pcName} 크게 보기</button>
    </article>
  ),
}))
vi.mock('../features/remoteControl/RemoteControlDialog', () => ({
  RemoteControlDialog: ({ pc, mode, startViewOnly, headerActions, onAllowControl, onClose }: {
    pc: { pcName: string }
    mode?: string
    startViewOnly?: boolean
    headerActions?: React.ReactNode
    onAllowControl?: (sessionId: string) => void
    onClose: () => void
  }) => (
    <div role="dialog" aria-label={`${pc.pcName} 확대 모달`} data-mode={mode} data-start-view-only={String(Boolean(startViewOnly))}>
      <span>{pc.pcName} 원격 화면</span>
      {headerActions}
      <button type="button" onClick={() => onAllowControl?.('session-1')}>제어 허용</button>
      <button type="button" onClick={onClose}>모달 닫기</button>
    </div>
  ),
}))

const room = {
  groupId: 33, name: '315호', aiActivityEnabled: false, internetLockdownEnabled: false, usbBlockEnabled: false,
  pcs: [
    { macAddress: 'AA', pcName: '315-01', status: 'ONLINE', aiLocked: false },
    { macAddress: 'BB', pcName: '315-02', status: 'ONLINE', aiLocked: true },
  ],
  records: [{ id: 1, observedAt: '2026-12-04T10:11:12', pcName: '315-01', type: 'SEARCH_QUERY', text: '자바 정렬' }],
}

function renderPage() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })
  return render(<QueryClientProvider client={queryClient}><TeacherPanelPage /></QueryClientProvider>)
}

describe('TeacherPanelPage', () => {
  afterEach(() => { cleanup(); sessionStorage.clear(); window.location.hash = '' })

  beforeEach(() => {
    window.location.hash = '#code=abc'
    mocks.login.mockReset().mockResolvedValue({ token: 't', groupId: 33, name: '315호' })
    mocks.state.mockReset().mockResolvedValue(room)
    mocks.update.mockReset().mockResolvedValue(room)
    mocks.release.mockReset().mockResolvedValue({ released: 1 })
    mocks.power.mockReset().mockResolvedValue({ queued: 2 })
    mocks.allowControl.mockReset().mockResolvedValue(undefined)
    for (const mock of [mocks.screenLock, mocks.notice, mocks.clearNotice, mocks.reply, mocks.setStatus]) mock.mockReset().mockResolvedValue(room)
  })

  it('locks student screens, sends a notice and answers a report from the panel', async () => {
    mocks.state.mockResolvedValue({ ...room, requests: [
      { id: 7, macAddress: 'AA', pcName: '315-01', groupName: '315호', source: 'STUDENT', category: 'BROKEN', categoryLabel: '고장 신고', message: '키보드가 안 돼요', status: 'OPEN', createdAt: '2026-12-04T10:11:12', studentNo: '20231234', studentName: '홍길동' },
    ] })
    const user = userEvent.setup()
    renderPage()
    await user.type(screen.getByLabelText('비밀번호'), 'panel-test-pw')
    await user.click(screen.getByRole('button', { name: '열기' }))

    await user.click(await screen.findByRole('button', { name: '잠그기' }))
    let dialog = screen.getByRole('dialog', { name: '학생 PC 화면 잠금' })
    await user.type(within(dialog).getByRole('textbox'), '시험지를 기다려 주세요')
    await user.click(within(dialog).getByRole('button', { name: '잠그기' }))
    expect(mocks.screenLock).toHaveBeenCalledWith('t', true, '시험지를 기다려 주세요')

    await user.click(screen.getByRole('button', { name: '공지 보내기' }))
    dialog = screen.getByRole('dialog', { name: '학생 PC 공지' })
    expect(within(dialog).getByRole('button', { name: '보내기' })).toBeDisabled()
    await user.type(within(dialog).getByRole('textbox'), '휴대폰을 가방에 넣어 주세요')
    await user.click(within(dialog).getByRole('button', { name: '보내기' }))
    expect(mocks.notice).toHaveBeenCalledWith('t', '휴대폰을 가방에 넣어 주세요')

    const reports = screen.getByRole('region', { name: '문의·고장 접수' })
    expect(within(reports).getByText('20231234 홍길동')).toBeInTheDocument()
    await user.click(within(reports).getByRole('button', { name: '답변' }))
    dialog = screen.getByRole('dialog', { name: '문의 답변' })
    await user.type(within(dialog).getByRole('textbox'), '새 키보드로 바꿀게요')
    await user.click(within(dialog).getByRole('button', { name: '답변 저장' }))
    expect(mocks.reply).toHaveBeenCalledWith('t', 7, '새 키보드로 바꿀게요', true)
  })

  it('asks before sending a classroom-wide power command', async () => {
    const user = userEvent.setup()
    renderPage()
    await user.type(screen.getByLabelText('비밀번호'), 'panel-test-pw')
    await user.click(screen.getByRole('button', { name: '열기' }))
    await screen.findByText('315호 시험 감독')

    await user.click(screen.getByRole('button', { name: '전체 재부팅' }))
    expect(mocks.power).not.toHaveBeenCalled()
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: '전체 재부팅' }))
    expect(mocks.power).toHaveBeenCalledWith('t', 'REBOOT', undefined)

    await user.click(screen.getByRole('button', { name: '전체 끄기' }))
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: '전체 끄기' }))
    expect(mocks.power).toHaveBeenLastCalledWith('t', 'SHUTDOWN', undefined)

    await user.click(screen.getByRole('button', { name: '전체 켜기' }))
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: '전체 켜기' }))
    expect(mocks.power).toHaveBeenLastCalledWith('t', 'WOL', undefined)
  })

  it('opens with the password, then releases locks and asks before turning on lockdown', async () => {
    const user = userEvent.setup()
    renderPage()

    await user.type(screen.getByLabelText('비밀번호'), 'panel-test-pw')
    await user.click(screen.getByRole('button', { name: '열기' }))
    expect(mocks.login).toHaveBeenCalledWith('abc', 'panel-test-pw')
    expect(await screen.findByText('315호 시험 감독')).toBeInTheDocument()
    expect(screen.getByText('315-01 화면')).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: '315-02 잠금 해제' }))
    expect(mocks.release).toHaveBeenLastCalledWith('t', 'BB')

    await user.click(screen.getByRole('checkbox', { name: '인터넷 차단' }))
    expect(mocks.update).not.toHaveBeenCalled()
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: '차단 켜기' }))
    expect(mocks.update).toHaveBeenCalledWith('t', { internetLockdownEnabled: true })

    await user.click(screen.getByRole('checkbox', { name: 'USB 차단' }))
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'USB 차단 켜기' }))
    expect(mocks.update).toHaveBeenCalledWith('t', { usbBlockEnabled: true })

    await user.click(screen.getByRole('button', { name: '315-01 크게 보기' }))
    const modal = screen.getByRole('dialog', { name: '315-01 확대 모달' })
    expect(modal).toHaveAttribute('data-start-view-only', 'true')
    await user.click(within(modal).getByRole('button', { name: '모달 닫기' }))
    expect(screen.queryByRole('dialog', { name: '315-01 확대 모달' })).not.toBeInTheDocument()
  })

  it('controls and powers one student PC from its enlarged screen', async () => {
    const user = userEvent.setup()
    renderPage()
    await user.type(screen.getByLabelText('비밀번호'), 'panel-test-pw')
    await user.click(screen.getByRole('button', { name: '열기' }))
    await screen.findByText('315호 시험 감독')

    await user.click(screen.getByRole('button', { name: '315-01 크게 보기' }))
    const modal = screen.getByRole('dialog', { name: '315-01 확대 모달' })
    await user.click(within(modal).getByRole('button', { name: '제어 허용' }))
    expect(mocks.allowControl).toHaveBeenCalledWith('t', 'session-1')

    await user.click(within(modal).getByRole('button', { name: '재부팅' }))
    expect(mocks.power).not.toHaveBeenCalled()
    const confirm = screen.getByRole('alertdialog')
    expect(confirm).toHaveTextContent('315-01 재부팅')
    await user.click(within(confirm).getByRole('button', { name: '재부팅' }))
    expect(mocks.power).toHaveBeenCalledWith('t', 'REBOOT', 'AA')
  })

  it('shows failed exam policies, open reports and wakes a PC that is off', async () => {
    mocks.state.mockResolvedValue({
      ...room,
      internetLockdownEnabled: true,
      pcs: [
        { macAddress: 'AA', pcName: '315-01', status: 'ONLINE', aiLocked: false, lockdownState: 'ACTIVE' },
        { macAddress: 'BB', pcName: '315-02', status: 'ONLINE', aiLocked: false, lockdownState: 'FAILED', lockdownDetail: 'FIREWALL_SERVICE_STOPPED' },
        { macAddress: 'CC', pcName: '315-03', status: 'OFFLINE', aiLocked: false },
        { macAddress: 'DD', pcName: '315-04', status: 'BROKEN', aiLocked: false },
      ],
      requests: [{ id: 9, macAddress: 'AA', pcName: '315-01', source: 'STUDENT', category: 'BROKEN', categoryLabel: '고장 신고', message: '마우스가 안 움직여요', status: 'OPEN', createdAt: '2026-12-19T10:20:00' }],
    })
    const user = userEvent.setup()
    renderPage()
    await user.type(screen.getByLabelText('비밀번호'), 'panel-test-pw')
    await user.click(screen.getByRole('button', { name: '열기' }))
    await screen.findByText('315호 시험 감독')

    expect(screen.getByText('차단 중 1')).toBeInTheDocument()
    expect(screen.getByText('실패 1')).toBeInTheDocument()
    expect(screen.getByText(/인터넷 차단 실패 · Windows 방화벽 서비스/)).toBeInTheDocument()
    expect(screen.getByText('문의·고장 1건')).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: '문의·고장 접수 1건' })).toBeInTheDocument()
    expect(screen.getByText(/마우스가 안 움직여요/)).toBeInTheDocument()

    expect(screen.queryByRole('button', { name: '315-04 켜기' })).not.toBeInTheDocument()
    expect(screen.getByText(/응답하지 않는 PC 1대/)).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '315-03 켜기' }))
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: '켜기' }))
    expect(mocks.power).toHaveBeenCalledWith('t', 'WOL', 'CC')
  })

  it('shows search records and retries failed screens', async () => {
    const user = userEvent.setup()
    renderPage()
    await user.type(screen.getByLabelText('비밀번호'), 'panel-test-pw')
    await user.click(screen.getByRole('button', { name: '열기' }))

    expect(await screen.findByText('검색 · 자바 정렬')).toBeInTheDocument()
    await user.click(screen.getByText('315-01 화면'))
    expect(screen.getByText('화면 연결에 실패한 PC 1대')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '실패한 PC만 다시 연결' }))
    expect(screen.queryByText('화면 연결에 실패한 PC 1대')).not.toBeInTheDocument()
  })

  it('shows the server message for a wrong password', async () => {
    mocks.login.mockRejectedValue(new ApiError('비밀번호가 맞지 않습니다.', 403))
    const user = userEvent.setup()
    renderPage()

    await user.type(screen.getByLabelText('비밀번호'), 'nope')
    await user.click(screen.getByRole('button', { name: '열기' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('비밀번호가 맞지 않습니다.')
  })

  it('asks to reopen from the desktop icon when there is no code or session', () => {
    window.location.hash = ''
    renderPage()

    expect(screen.getByText(/시험 감독 아이콘/)).toBeInTheDocument()
    expect(screen.queryByLabelText('비밀번호')).not.toBeInTheDocument()
  })
})
