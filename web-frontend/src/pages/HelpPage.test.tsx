import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../api/client'
import { HelpPage } from './HelpPage'

const mocks = vi.hoisted(() => ({ session: vi.fn(), submit: vi.fn(), mine: vi.fn(), preview: vi.fn() }))

vi.mock('../features/helpDesk/api', () => ({
  helpDeskStudentApi: { session: mocks.session, submit: mocks.submit, mine: mocks.mine, preview: mocks.preview },
}))

function renderPage() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })
  return render(<QueryClientProvider client={queryClient}><HelpPage /></QueryClientProvider>)
}

async function fillStudent(user: ReturnType<typeof userEvent.setup>, studentNo = '20231234', studentName = '홍길동') {
  await user.type(await screen.findByLabelText('학번'), studentNo)
  await user.type(screen.getByLabelText('이름'), studentName)
}

describe('HelpPage', () => {
  afterEach(() => { cleanup(); window.location.hash = ''; window.sessionStorage.clear() })

  beforeEach(() => {
    window.location.hash = '#code=abc'
    URL.createObjectURL = vi.fn(() => 'blob:screen')
    URL.revokeObjectURL = vi.fn()
    mocks.session.mockReset().mockResolvedValue({ pcName: '315-07', classroomName: '315호' })
    mocks.submit.mockReset().mockResolvedValue({ id: 1, createdAt: '2026-12-19T10:00:00', screenshot: true })
    mocks.mine.mockReset().mockResolvedValue([])
    mocks.preview.mockReset().mockResolvedValue(new Blob(['jpeg'], { type: 'image/jpeg' }))
  })

  it('sends the student number, name, category, message and the screen for this PC', async () => {
    const user = userEvent.setup()
    renderPage()
    expect(await screen.findByText('315호 315-07')).toBeInTheDocument()
    expect(screen.getByText(/학번과 이름을 적으면/)).toBeInTheDocument()
    expect(screen.getByLabelText('접수 시각')).toHaveAttribute('readonly')
    expect(await screen.findByRole('img', { name: '함께 보낼 화면' })).toBeInTheDocument()

    await user.click(screen.getByRole('radio', { name: /불편 신고/ }))
    await user.type(screen.getByLabelText('내용'), '  컴퓨터가 너무 느려요  ')
    expect(screen.getByRole('button', { name: '보내기' })).toBeDisabled()
    await fillStudent(user)
    await user.click(screen.getByRole('button', { name: '보내기' }))

    expect(mocks.submit).toHaveBeenCalledWith('abc', { studentNo: '20231234', studentName: '홍길동', category: 'INCONVENIENCE', message: '컴퓨터가 너무 느려요', includeScreenshot: true })
    expect(await screen.findByText(/접수했습니다/)).toBeInTheDocument()
    expect(screen.getByLabelText('내용')).toHaveValue('')
    expect(mocks.mine).toHaveBeenCalledWith('abc', { studentNo: '20231234', studentName: '홍길동' })
  })

  it('leaves the screen out when the student unticks it', async () => {
    const user = userEvent.setup()
    renderPage()
    await user.click(await screen.findByRole('checkbox', { name: '지금 화면 함께 보내기' }))
    await fillStudent(user)
    await user.type(screen.getByLabelText('내용'), '마우스가 안 돼요')
    await user.click(screen.getByRole('button', { name: '보내기' }))
    expect(mocks.submit).toHaveBeenCalledWith('abc', expect.objectContaining({ includeScreenshot: false }))
  })

  it('rejects a student number with spaces before sending', async () => {
    const user = userEvent.setup()
    renderPage()
    await fillStudent(user, '2023 12')
    await user.type(screen.getByLabelText('내용'), '모니터가 안 켜져요')
    expect(screen.getByText(/숫자나 영문 4~20자/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '보내기' })).toBeDisabled()
  })

  it('shows earlier reports for the same student with the staff reply', async () => {
    mocks.mine.mockResolvedValue([
      { id: 3, categoryLabel: '고장 신고', pcName: '315-07', message: '마우스가 안 움직여요', status: 'DONE', createdAt: '2026-12-19T10:00:00', reply: '마우스를 바꿨습니다.', repliedAt: '2026-12-19T10:20:00' },
      { id: 4, categoryLabel: '불편 신고', message: '너무 느려요', status: 'OPEN', createdAt: '2026-12-19T11:00:00' },
    ])
    const user = userEvent.setup()
    renderPage()
    await fillStudent(user)
    expect(mocks.mine).not.toHaveBeenCalled()
    await user.click(screen.getByRole('button', { name: '내 문의 보기' }))
    expect(await screen.findByText('마우스를 바꿨습니다.')).toBeInTheDocument()
    expect(screen.getByText('답변 완료')).toBeInTheDocument()
    expect(screen.getByText('확인 중')).toBeInTheDocument()
    expect(mocks.mine).toHaveBeenCalledWith('abc', { studentNo: '20231234', studentName: '홍길동' })
  })

  it('shows the server message when a report cannot be sent', async () => {
    mocks.submit.mockRejectedValue(new ApiError('이 PC에서 방금 여러 건을 보냈습니다. 잠시 후 다시 보내 주세요.', 429))
    const user = userEvent.setup()
    renderPage()
    await fillStudent(user)
    await user.type(screen.getByLabelText('내용'), '모니터가 안 켜져요')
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
