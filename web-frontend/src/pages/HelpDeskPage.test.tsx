import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { HelpDeskPage } from './HelpDeskPage'

const mocks = vi.hoisted(() => ({ list: vi.fn(), setStatus: vi.fn(), showToast: vi.fn(), permissions: new Set<string>() }))

vi.mock('../components/ui/ToastProvider', () => ({ useToast: () => ({ showToast: mocks.showToast }) }))
vi.mock('../auth/AuthProvider', () => ({ useAuth: () => ({ hasPermission: (permission: string) => mocks.permissions.has(permission) }) }))
vi.mock('../features/helpDesk/api', () => ({ helpDeskApi: { list: mocks.list, setStatus: mocks.setStatus } }))

const requests = [
  { id: 1, macAddress: 'AA', pcName: '315-07', groupName: '315호', source: 'STUDENT', category: 'BROKEN', categoryLabel: '고장 신고', message: '모니터가 안 켜져요', status: 'OPEN', createdAt: '2026-12-19T10:00:00' },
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
