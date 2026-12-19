import { useMemo, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Check, RefreshCw, RotateCcw, Search } from 'lucide-react'
import { useAuth } from '../auth/AuthProvider'
import { EmptyState, PageError, PageLoading } from '../components/ui/PageState'
import { useToast } from '../components/ui/ToastProvider'
import { helpDeskApi, type HelpRequest, type HelpRequestStatus } from '../features/helpDesk/api'

type StatusFilter = HelpRequestStatus | 'all'
type SourceFilter = 'all' | 'STUDENT' | 'AUTO'

function formatDate(value?: string | null) {
  return value ? new Date(value).toLocaleString('ko-KR') : '-'
}

/** 학생 문의센터 신고와 에이전트가 감지한 고장을 함께 보고 처리한다. */
export function HelpDeskPage() {
  const { hasPermission } = useAuth()
  const canHandle = hasPermission('BROKEN_PC_REGISTER_EDIT')
  const { showToast } = useToast()
  const queryClient = useQueryClient()
  const [status, setStatus] = useState<StatusFilter>('OPEN')
  const [source, setSource] = useState<SourceFilter>('all')
  const [groupName, setGroupName] = useState('all')
  const [search, setSearch] = useState('')
  const query = useQuery({
    queryKey: ['help-desk', status],
    queryFn: () => helpDeskApi.list(status === 'all' ? undefined : status),
    refetchInterval: 30_000,
  })
  const update = useMutation({
    mutationFn: ({ id, next }: { id: number; next: HelpRequestStatus }) => helpDeskApi.setStatus(id, next),
    onSuccess: async (_, { next }) => {
      await queryClient.invalidateQueries({ queryKey: ['help-desk'] })
      showToast(next === 'DONE' ? '처리 완료로 바꿨습니다.' : '다시 처리 전으로 바꿨습니다.')
    },
    onError: (error) => showToast(error instanceof Error ? error.message : '처리 상태를 바꾸지 못했습니다.', 'error'),
  })

  const rooms = useMemo(() => [...new Set((query.data || []).map((item) => item.groupName).filter((name): name is string => Boolean(name)))]
    .sort((left, right) => left.localeCompare(right, 'ko-KR')), [query.data])
  const rows = useMemo(() => {
    const needle = search.trim().toLocaleLowerCase('ko-KR')
    return (query.data || []).filter((item) => {
      if (source !== 'all' && item.source !== source) return false
      if (groupName !== 'all' && item.groupName !== groupName) return false
      if (!needle) return true
      return [item.pcName, item.groupName, item.message, item.categoryLabel, item.ipAddress]
        .some((value) => value?.toLocaleLowerCase('ko-KR').includes(needle))
    })
  }, [query.data, source, groupName, search])

  if (!query.data && query.isLoading) return <section className="content-section"><PageLoading /></section>
  if (!query.data && query.error) return <section className="content-section"><PageError message={query.error instanceof Error ? query.error.message : '접수 목록을 불러오지 못했습니다.'} onRetry={() => void query.refetch()} /></section>
  const openCount = (query.data || []).filter((item) => item.status === 'OPEN').length

  return <section className="content-section">
    <header className="page-header">
      <div><h1>문의·고장 접수</h1><p>학생이 바탕화면 문의센터로 보낸 신고와 PC가 스스로 감지한 고장입니다.{status !== 'DONE' && ` 처리 전 ${openCount}건`}</p></div>
      <button className="icon-button bordered" onClick={() => void query.refetch()} aria-label="새로고침"><RefreshCw size={17} /></button>
    </header>
    {query.isError && <div className="form-error" role="alert">새 데이터 갱신에 실패해 마지막으로 받은 목록을 표시하고 있습니다.</div>}
    <div className="section-toolbar"><div><h2>접수 목록</h2><p>{rows.length}건 표시</p></div><div className="toolbar-actions">
      <label className="toolbar-search"><Search size={16} /><input value={search} onChange={(event) => setSearch(event.target.value)} placeholder="PC, 강의실, 내용 검색" /></label>
      <select value={status} onChange={(event) => setStatus(event.target.value as StatusFilter)} aria-label="처리 상태 필터"><option value="OPEN">처리 전</option><option value="DONE">처리 완료</option><option value="all">전체</option></select>
      <select value={source} onChange={(event) => setSource(event.target.value as SourceFilter)} aria-label="구분 필터"><option value="all">전체 구분</option><option value="STUDENT">학생 신고</option><option value="AUTO">자동 감지</option></select>
      <select value={groupName} onChange={(event) => setGroupName(event.target.value)} aria-label="강의실 필터"><option value="all">전체 강의실</option>{rooms.map((room) => <option key={room} value={room}>{room}</option>)}</select>
    </div></div>
    {!rows.length ? <EmptyState message={status === 'OPEN' ? '처리할 접수가 없습니다.' : '접수 내역이 없습니다.'} /> : <div className="table-scroll"><table className="data-table">
      <thead><tr><th>접수 시각</th><th>강의실</th><th>PC 이름</th><th>구분</th><th>내용</th><th>상태</th>{canHandle && <th aria-label="처리" />}</tr></thead>
      <tbody>{rows.map((item) => <Row key={item.id} item={item} canHandle={canHandle} busy={update.isPending} onChange={(next) => update.mutate({ id: item.id, next })} />)}</tbody>
    </table></div>}
  </section>
}

function Row({ item, canHandle, busy, onChange }: { item: HelpRequest; canHandle: boolean; busy: boolean; onChange: (next: HelpRequestStatus) => void }) {
  const done = item.status === 'DONE'
  return <tr>
    <td>{formatDate(item.createdAt)}</td>
    <td>{item.groupName || '-'}</td>
    <td><strong>{item.pcName || item.macAddress}</strong></td>
    <td><span className={`help-source ${item.source === 'AUTO' ? 'auto' : 'student'}`}>{item.source === 'AUTO' ? '자동 감지' : '학생 신고'}</span> {item.categoryLabel}</td>
    <td className="help-message-cell">{item.message}</td>
    <td>{done ? <span className="status-badge online" title={`${item.resolvedBy || ''} ${formatDate(item.resolvedAt)}`}>처리 완료</span> : <span className="status-badge warning">처리 전</span>}</td>
    {canHandle && <td><div className="row-actions">{done
      ? <button className="button secondary compact" disabled={busy} onClick={() => onChange('OPEN')}><RotateCcw size={14} />다시 열기</button>
      : <button className="button primary compact" disabled={busy} onClick={() => onChange('DONE')}><Check size={14} />처리 완료</button>}</div></td>}
  </tr>
}
