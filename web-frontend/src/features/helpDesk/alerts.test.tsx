import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { HelpDeskAlertProvider, HelpDeskNavBadge, useHelpDeskAlerts } from './alerts'

const mocks = vi.hoisted(() => ({ list: vi.fn(), showToast: vi.fn() }))

vi.mock('../../auth/AuthProvider', () => ({ useAuth: () => ({ hasPermission: (permission: string) => permission === 'BROKEN_PC_VIEW' }) }))
vi.mock('../../components/ui/ToastProvider', () => ({ useToast: () => ({ showToast: mocks.showToast }) }))
vi.mock('./api', () => ({ helpDeskApi: { list: mocks.list } }))

const first = { id: 1, macAddress: 'AA', pcName: '315-07', groupName: '315호', source: 'STUDENT', category: 'BROKEN', categoryLabel: '고장 신고', message: 'x', status: 'OPEN', createdAt: '2026-12-19T10:00:00' }
const second = { ...first, id: 2, pcName: '316-02', groupName: '316호', source: 'AUTO', categoryLabel: '블루스크린 발생' }

function Probe() {
  const alerts = useHelpDeskAlerts()
  return <div>
    <span>새 {alerts.fresh.size}</span>
    <HelpDeskNavBadge />
    <button type="button" onClick={() => alerts.acknowledge()}>확인</button>
    <button type="button" onClick={() => alerts.setBlink(!alerts.blink)}>깜빡임</button>
  </div>
}

describe('HelpDeskAlertProvider', () => {
  let queryClient: QueryClient
  afterEach(() => { cleanup(); localStorage.clear() })
  beforeEach(() => {
    queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    mocks.list.mockReset().mockResolvedValue([first])
    mocks.showToast.mockReset()
  })

  it('blinks and announces only reports that arrive after the page was opened', async () => {
    const user = userEvent.setup()
    render(<QueryClientProvider client={queryClient}><HelpDeskAlertProvider><Probe /></HelpDeskAlertProvider></QueryClientProvider>)
    expect(await screen.findByLabelText('처리 전 1건')).not.toHaveClass('blink')
    expect(screen.getByText('새 0')).toBeInTheDocument()
    expect(mocks.showToast).not.toHaveBeenCalled()

    mocks.list.mockResolvedValue([second, first])
    await act(() => queryClient.invalidateQueries({ queryKey: ['help-desk'] }))
    await waitFor(() => expect(screen.getByText('새 1')).toBeInTheDocument())
    expect(screen.getByLabelText('처리 전 2건')).toHaveClass('blink')
    expect(mocks.showToast).toHaveBeenCalledWith('새 고장 감지: 316호 316-02 블루스크린 발생')
    expect(document.title).toContain('(1) 새 접수')

    await user.click(screen.getByRole('button', { name: '깜빡임' }))
    expect(screen.getByLabelText('처리 전 2건')).not.toHaveClass('blink')
    expect(localStorage.getItem('helpDesk.blink')).toBe('off')
    await user.click(screen.getByRole('button', { name: '확인' }))
    expect(screen.getByText('새 0')).toBeInTheDocument()
    expect(document.title).not.toContain('새 접수')
  })
})
