import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../api/client'
import { HelpPage } from './HelpPage'

const mocks = vi.hoisted(() => ({ session: vi.fn(), submit: vi.fn() }))

vi.mock('../features/helpDesk/api', () => ({
  helpDeskStudentApi: { session: mocks.session, submit: mocks.submit },
}))

function renderPage() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })
  return render(<QueryClientProvider client={queryClient}><HelpPage /></QueryClientProvider>)
}

describe('HelpPage', () => {
  afterEach(() => { cleanup(); window.location.hash = '' })

  beforeEach(() => {
    window.location.hash = '#code=abc'
    mocks.session.mockReset().mockResolvedValue({ pcName: '315-07', classroomName: '315호' })
    mocks.submit.mockReset().mockResolvedValue({ id: 1 })
  })

  it('sends the chosen category and message for this PC', async () => {
    const user = userEvent.setup()
    renderPage()
    expect(await screen.findByText('315호 315-07')).toBeInTheDocument()

    expect(screen.getByRole('button', { name: '보내기' })).toBeDisabled()
    await user.click(screen.getByRole('radio', { name: /불편 신고/ }))
    await user.type(screen.getByLabelText('내용'), '  컴퓨터가 너무 느려요  ')
    await user.click(screen.getByRole('button', { name: '보내기' }))

    expect(mocks.submit).toHaveBeenCalledWith('abc', 'INCONVENIENCE', '컴퓨터가 너무 느려요')
    expect(await screen.findByText('접수했습니다')).toBeInTheDocument()
  })

  it('shows the server message when a report cannot be sent', async () => {
    mocks.submit.mockRejectedValue(new ApiError('이 PC에서 방금 여러 건을 보냈습니다. 잠시 후 다시 보내 주세요.', 429))
    const user = userEvent.setup()
    renderPage()
    await user.type(await screen.findByLabelText('내용'), '모니터가 안 켜져요')
    await user.click(screen.getByRole('button', { name: '보내기' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('잠시 후 다시 보내 주세요')
  })

  it('asks to reopen from the desktop icon without a code or with an expired one', async () => {
    window.location.hash = ''
    renderPage()
    expect(screen.getByText(/문의센터 아이콘으로 다시 열어/)).toBeInTheDocument()
    expect(screen.queryByLabelText('내용')).not.toBeInTheDocument()
    cleanup()

    window.location.hash = '#code=old'
    mocks.session.mockRejectedValue(new ApiError('바탕화면의 문의센터 아이콘으로 다시 열어 주세요.', 403))
    renderPage()
    expect(await screen.findByRole('alert')).toHaveTextContent('다시 열어 주세요')
  })
})
