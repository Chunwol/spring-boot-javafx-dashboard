import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ExamSettingsPage } from './ExamSettingsPage'

const mocks = vi.hoisted(() => ({
  permissions: new Set<string>(),
  classrooms: vi.fn(),
  updateClassroom: vi.fn(),
  pcs: vi.fn(),
  policy: vi.fn(),
  savePolicy: vi.fn(),
  events: vi.fn(),
  releaseClassroom: vi.fn(),
  teacherPanel: vi.fn(),
  setTeacherPanelPassword: vi.fn(),
  showToast: vi.fn(),
}))

vi.mock('../auth/AuthProvider', () => ({
  useAuth: () => ({ hasPermission: (permission: string) => mocks.permissions.has(permission) }),
}))

vi.mock('../components/ui/ToastProvider', () => ({
  useToast: () => ({ showToast: mocks.showToast }),
}))

vi.mock('../features/exam/api', () => ({
  examApi: {
    classrooms: mocks.classrooms,
    updateClassroom: mocks.updateClassroom,
    pcs: mocks.pcs,
    policy: mocks.policy,
    savePolicy: mocks.savePolicy,
    teacherPanel: mocks.teacherPanel,
    setTeacherPanelPassword: mocks.setTeacherPanelPassword,
  },
}))

vi.mock('../features/aiActivity/api', () => ({
  aiActivityApi: { events: mocks.events, release: vi.fn(), releaseClassroom: mocks.releaseClassroom },
}))

function renderPage(path = '/settings/exam') {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[path]}><ExamSettingsPage /></MemoryRouter>
    </QueryClientProvider>,
  )
}

describe('ExamSettingsPage', () => {
  afterEach(cleanup)

  beforeEach(() => {
    mocks.permissions = new Set(['AI_POLICY_EDIT', 'AI_ACTIVITY_VIEW', 'AI_LOCK_RELEASE'])
    mocks.classrooms.mockReset().mockResolvedValue([{
      groupId: 315, name: '315호', aiActivityEnabled: true, internetLockdownEnabled: false,
      studentPcs: 40, onlinePcs: 38, aiLockedPcs: 1, lockdownStates: { OFF: 38 }, teacherResetEnabled: false,
      usbBlockEnabled: false, usbBlockStates: { OFF: 38 },
    }])
    mocks.updateClassroom.mockReset().mockResolvedValue({})
    mocks.pcs.mockReset().mockResolvedValue([])
    mocks.policy.mockReset().mockResolvedValue({
      blockedDomains: ['chatgpt.com'], blockedProcesses: ['ollama.exe'], blockedUrls: ['google.com/search@udm=50'], allowedAddresses: [],
      warningTitle: '부정행위 감지되었습니다.', warningMessage: '동양미래대학교 컴퓨터공학부 사무실로 문의해주세요.', version: 0,
    })
    mocks.savePolicy.mockReset().mockResolvedValue({})
    mocks.events.mockReset().mockResolvedValue([])
    mocks.teacherPanel.mockReset().mockResolvedValue({ passwordConfigured: false })
    mocks.setTeacherPanelPassword.mockReset().mockResolvedValue(undefined)
    mocks.releaseClassroom.mockReset().mockResolvedValue({ released: 1 })
    mocks.showToast.mockReset()
  })

  it('asks for confirmation before turning on internet lockdown', async () => {
    const user = userEvent.setup()
    renderPage()

    await user.click(await screen.findByRole('checkbox', { name: '315호 인터넷 차단' }))
    expect(mocks.updateClassroom).not.toHaveBeenCalled()
    const dialog = screen.getByRole('alertdialog')
    expect(dialog).toHaveTextContent('기존 방화벽 규칙은 그대로 두며')

    await user.click(within(dialog).getByRole('button', { name: '차단 켜기' }))
    expect(mocks.updateClassroom).toHaveBeenCalledWith(315, { internetLockdownEnabled: true })
  })

  it('asks for confirmation before turning on USB block', async () => {
    const user = userEvent.setup()
    renderPage()

    await user.click(await screen.findByRole('checkbox', { name: '315호 USB 차단' }))
    expect(mocks.updateClassroom).not.toHaveBeenCalled()
    const dialog = screen.getByRole('alertdialog')
    expect(dialog).toHaveTextContent('USB 메모리·외장하드·휴대폰 파일 전송(MTP)')

    await user.click(within(dialog).getByRole('button', { name: 'USB 차단 켜기' }))
    expect(mocks.updateClassroom).toHaveBeenCalledWith(315, { usbBlockEnabled: true })
  })

  it('warns what gets erased before turning on the teacher PC reset', async () => {
    const user = userEvent.setup()
    renderPage()

    await user.click(await screen.findByRole('checkbox', { name: '315호 교수PC 초기화' }))
    const dialog = screen.getByRole('alertdialog')
    expect(dialog).toHaveTextContent('저장한 비밀번호')
    expect(dialog).toHaveTextContent('7일')

    await user.click(within(dialog).getByRole('button', { name: '초기화 켜기' }))
    expect(mocks.updateClassroom).toHaveBeenCalledWith(315, { teacherResetEnabled: true })
  })

  it('saves the policy as cleaned lists', async () => {
    const user = userEvent.setup()
    renderPage('/settings/exam?tab=policy')

    const domains = await screen.findByLabelText(/차단 사이트/)
    await user.clear(domains)
    await user.type(domains, 'chatgpt.com{enter}{enter}claude.ai')
    const urls = screen.getByLabelText(/차단 주소/)
    expect(urls).toHaveValue('google.com/search@udm=50')
    await user.type(urls, '{enter}bing.com/chat')
    await user.type(screen.getByLabelText('추가 허용 주소'), '10.20.0.15')
    await user.click(screen.getByRole('button', { name: '저장' }))

    expect(mocks.savePolicy).toHaveBeenCalledWith({
      blockedDomains: ['chatgpt.com', 'claude.ai'],
      blockedProcesses: ['ollama.exe'],
      blockedUrls: ['google.com/search@udm=50', 'bing.com/chat'],
      allowedAddresses: ['10.20.0.15'],
      warningTitle: '부정행위 감지되었습니다.',
      warningMessage: '동양미래대학교 컴퓨터공학부 사무실로 문의해주세요.',
    })
  })

  it('changes the teacher panel password from the policy tab', async () => {
    const user = userEvent.setup()
    renderPage('/settings/exam?tab=policy')

    await user.type(await screen.findByLabelText('새 감독창 비밀번호'), 'panel-test-pw')
    await user.click(screen.getByRole('button', { name: '비밀번호 저장' }))

    expect(mocks.setTeacherPanelPassword).toHaveBeenCalledWith('panel-test-pw')
  })

  it('lists records from every classroom by default and can narrow to one', async () => {
    mocks.events.mockResolvedValue([{
      id: 1, eventKey: 'k', macAddress: 'AA', groupId: 315, eventType: 'BROWSER_AI_DOMAIN',
      observedAt: '2026-12-04T06:00:00', hostname: '315-01', domain: 'chatgpt.com', lockActive: false,
    }])
    const user = userEvent.setup()
    renderPage('/settings/exam?tab=events')

    const row = (await screen.findByText('315-01')).closest('tr')!
    expect(within(row).getByText('315호')).toBeInTheDocument()
    expect(mocks.events).toHaveBeenLastCalledWith(null, { from: undefined, to: undefined })

    await user.selectOptions(screen.getByRole('combobox', { name: '강의실 선택' }), '315호')
    expect(mocks.events).toHaveBeenLastCalledWith(315, { from: undefined, to: undefined })
  })

  it('releases one locked PC or, after confirming, every locked PC in a classroom', async () => {
    mocks.pcs.mockResolvedValue([{ macAddress: 'AA:BB', pcName: '315-13', status: 'ONLINE', lockdownState: 'OFF', aiLocked: true }])
    const user = userEvent.setup()
    renderPage()

    await user.click(await screen.findByRole('button', { name: '315호 전체 잠금 해제' }))
    expect(mocks.releaseClassroom).not.toHaveBeenCalled()
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: '전체 해제' }))
    expect(mocks.releaseClassroom).toHaveBeenLastCalledWith(315, undefined)

    await user.click(screen.getByRole('button', { name: '315호 PC별 상태 보기' }))
    await user.click(await screen.findByRole('button', { name: '315-13 잠금 해제' }))
    expect(mocks.releaseClassroom).toHaveBeenLastCalledWith(315, 'AA:BB')
  })

  it('shows read-only state without edit permission and hides records without view permission', async () => {
    mocks.permissions = new Set(['AI_LOCK_RELEASE'])
    renderPage()

    expect(await screen.findByText('315호')).toBeInTheDocument()
    expect(screen.queryByRole('checkbox')).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '감지 기록' })).not.toBeInTheDocument()
  })
})
