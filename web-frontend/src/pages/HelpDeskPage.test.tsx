import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { HelpDeskPage } from './HelpDeskPage'

const mocks = vi.hoisted(() => ({ list: vi.fn(), setStatus: vi.fn(), reply: vi.fn(), screenshot: vi.fn(), createBroken: vi.fn(), showToast: vi.fn(), permissions: new Set<string>() }))

vi.mock('../components/ui/ToastProvider', () => ({ useToast: () => ({ showToast: mocks.showToast }) }))
vi.mock('../auth/AuthProvider', () => ({ useAuth: () => ({ hasPermission: (permission: string) => mocks.permissions.has(permission) }) }))
vi.mock('../features/helpDesk/api', () => ({ helpDeskApi: { list: mocks.list, setStatus: mocks.setStatus, reply: mocks.reply, screenshot: mocks.screenshot } }))
vi.mock('../features/broken/api', () => ({ brokenPcApi: { create: mocks.createBroken } }))

const requests = [
  { id: 1, macAddress: 'AA', pcName: '315-07', groupName: '315호', source: 'STUDENT', category: 'BROKEN', categoryLabel: '고장 신고', message: '모니터가 안 켜져요', status: 'OPEN', createdAt: '2026-12-19T10:00:00', studentNo: '20231234', studentName: '홍길동', hasScreenshot: true },
  { id: 2, macAddress: 'BB', pcName: '316-02', groupName: '316호', source: 'AUTO', category: 'FAULT', categoryLabel: '블루스크린 발생', faultCode: 'BSOD', message: '블루스크린 발생 - 중지 코드 0x0000007E', status: 'OPEN', createdAt: '2026-12-19T09:00:00' },
]

function renderPage() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })
  return render(<QueryClientProvider client={queryClient}><HelpDeskPage /></QueryClientProvider>)
}

describe('HelpDeskPage', () => {
  afterEach(cleanup)

  beforeEach(() => {
    mocks.permissions = new Set(['BROKEN_PC_VIEW', 'BROKEN_PC_REGISTER_EDIT'])
    mocks.list.mockReset().mockResolvedValue(requests)
    mocks.setStatus.mockReset().mockResolvedValue({ ...requests[0], status: 'DONE' })
    mocks.reply.mockReset().mockResolvedValue({ ...requests[0], reply: '교체했습니다.' })
    mocks.screenshot.mockReset().mockResolvedValue(new Blob(['jpeg'], { type: 'image/jpeg' }))
    mocks.createBroken.mockReset().mockResolvedValue({})
    URL.createObjectURL = vi.fn(() => 'blob:screen')
    URL.revokeObjectURL = vi.fn()
  })

  it('shows who sent a report, opens the attached screen and registers a detected fault as a broken PC', async () => {
    const user = userEvent.setup()
    renderPage()
    const studentRow = (await screen.findByText('315-07')).closest('tr')!
    expect(within(studentRow).getByText('20231234 홍길동')).toBeInTheDocument()
    await user.click(within(studentRow).getByRole('button', { name: '화면 보기' }))
    expect(await screen.findByRole('img', { name: '학생이 함께 보낸 화면' })).toBeInTheDocument()
    expect(mocks.screenshot).toHaveBeenCalledWith(1)
    await user.click(within(screen.getByRole('dialog', { name: '함께 보낸 화면' })).getByRole('button', { name: '닫기' }))

    const faultRow = screen.getByText('316-02').closest('tr')!
    await user.click(within(faultRow).getByRole('button', { name: '고장 PC로 등록' }))
    expect(mocks.createBroken).toHaveBeenCalledWith({ macAddress: 'BB', note: '블루스크린 발생: 블루스크린 발생 - 중지 코드 0x0000007E' })
    expect(mocks.showToast).toHaveBeenCalledWith('316-02을 고장 PC 목록에 올렸습니다.')
  })

  it('splits reports by classroom and replies to a student report', async () => {
    const user = userEvent.setup()
    renderPage()
    await screen.findByText('모니터가 안 켜져요')

    await user.click(screen.getByRole('button', { name: /316호/ }))
    expect(screen.queryByText('모니터가 안 켜져요')).not.toBeInTheDocument()
    expect(screen.getByRole('heading', { name: '316호' })).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: /315호/ }))

    const row = screen.getByText('315-07').closest('tr')!
    await user.click(within(row).getByRole('button', { name: '답변' }))
    const dialog = screen.getByRole('dialog', { name: '문의 답변' })
    await user.type(within(dialog).getByLabelText('답변'), '모니터를 교체했습니다.')
    await user.click(within(dialog).getByRole('button', { name: '답변 저장' }))
    expect(mocks.reply).toHaveBeenCalledWith(1, '모니터를 교체했습니다.', true)
  })

  it('lists student reports and detected faults and marks one as handled', async () => {
    const user = userEvent.setup()
    renderPage()

    expect(await screen.findByText('모니터가 안 켜져요')).toBeInTheDocument()
    expect(mocks.list).toHaveBeenCalledWith('OPEN')
    const table = screen.getByRole('table')
    expect(within(table).getByText('학생 신고')).toBeInTheDocument()
    expect(within(table).getByText('자동 감지')).toBeInTheDocument()

    await user.selectOptions(screen.getByLabelText('구분 필터'), 'AUTO')
    expect(screen.queryByText('모니터가 안 켜져요')).not.toBeInTheDocument()
    const row = screen.getByText('316-02').closest('tr')!
    await user.click(within(row).getByRole('button', { name: '처리 완료' }))
    expect(mocks.setStatus).toHaveBeenCalledWith(2, 'DONE')
  })

  it('hides handling buttons without the edit permission', async () => {
    mocks.permissions = new Set(['BROKEN_PC_VIEW'])
    renderPage()
    expect(await screen.findByText('모니터가 안 켜져요')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '처리 완료' })).not.toBeInTheDocument()
  })
})
