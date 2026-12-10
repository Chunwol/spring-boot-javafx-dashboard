import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../api/client'
import { TeacherPanelPage } from './TeacherPanelPage'

const mocks = vi.hoisted(() => ({ login: vi.fn(), state: vi.fn(), update: vi.fn(), release: vi.fn(), power: vi.fn(), showToast: vi.fn() }))

vi.mock('../components/ui/ToastProvider', () => ({ useToast: () => ({ showToast: mocks.showToast }) }))
vi.mock('../features/teacherPanel/api', () => ({
  teacherPanelApi: { login: mocks.login, state: mocks.state, update: mocks.update, release: mocks.release, power: mocks.power },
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
  RemoteControlDialog: ({ pc, mode, onClose }: { pc: { pcName: string }; mode?: string; onClose: () => void }) => (
    <div role="dialog" aria-label={`${pc.pcName} 확대 모달`} data-mode={mode}>
      <span>{pc.pcName} 원격 화면</span>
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
    expect(mocks.power).toHaveBeenCalledWith('t', 'REBOOT')

    await user.click(screen.getByRole('button', { name: '전체 끄기' }))
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: '전체 끄기' }))
    expect(mocks.power).toHaveBeenLastCalledWith('t', 'SHUTDOWN')

    await user.click(screen.getByRole('button', { name: '전체 켜기' }))
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: '전체 켜기' }))
    expect(mocks.power).toHaveBeenLastCalledWith('t', 'WOL')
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
    expect(modal).toHaveAttribute('data-mode', 'view')
    await user.click(within(modal).getByRole('button', { name: '모달 닫기' }))
    expect(screen.queryByRole('dialog', { name: '315-01 확대 모달' })).not.toBeInTheDocument()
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
