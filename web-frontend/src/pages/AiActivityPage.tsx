import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { getClassrooms } from '../features/classrooms/api'
import { aiActivityApi } from '../features/aiActivity/api'
import { EmptyState, PageError, PageLoading } from '../components/ui/PageState'
import { useAuth } from '../auth/AuthProvider'

export function AiActivityPage() {
  const { hasPermission } = useAuth()
  const canRelease = hasPermission('AI_LOCK_RELEASE')
  const [groupId, setGroupId] = useState<number | null>(null)
  const queryClient = useQueryClient()
  const classrooms = useQuery({ queryKey: ['ai-activity-classrooms'], queryFn: getClassrooms })
  const selectedId = groupId ?? classrooms.data?.[0]?.groupId ?? null
  const events = useQuery({ queryKey: ['ai-activity-events', selectedId], queryFn: () => aiActivityApi.events(selectedId!), enabled: selectedId != null, refetchInterval: 15000 })
  const release = useMutation({ mutationFn: aiActivityApi.release, onSuccess: () => queryClient.invalidateQueries({ queryKey: ['ai-activity-events', selectedId] }) })

  if (classrooms.isLoading) return <section className="content-section"><PageLoading /></section>
  if (classrooms.isError) return <section className="content-section"><PageError message="강의실 목록을 불러오지 못했습니다." onRetry={() => void classrooms.refetch()} /></section>
  return <section className="content-section">
    <header className="page-header"><div><h1>AI 감지 기록</h1><p>강의실별 감지 사유와 잠금 상태를 확인합니다.</p></div>
      <select aria-label="강의실 선택" value={selectedId ?? ''} onChange={(event) => setGroupId(Number(event.target.value))}>{classrooms.data?.map((room) => <option key={room.groupId} value={room.groupId}>{room.groupName}</option>)}</select>
    </header>
    {events.isLoading ? <PageLoading /> : events.isError ? <PageError message="감지 기록을 불러오지 못했습니다." onRetry={() => void events.refetch()} /> : !(events.data || []).length ? <EmptyState message="감지 기록이 없습니다." /> : <div className="table-scroll"><table className="data-table"><thead><tr><th>시각</th><th>PC</th><th>사유</th><th>검색어</th><th>상태</th><th>관리</th></tr></thead><tbody>{events.data?.map((event) => <tr key={event.id}><td>{new Date(event.observedAt).toLocaleString()}</td><td>{event.hostname || event.macAddress}</td><td>{event.eventType}{event.domain ? ` · ${event.domain}` : ''}{event.processName ? ` · ${event.processName}` : ''}</td><td>{event.searchTerm || '—'}</td><td>{event.agentReleasedAt ? '해제 완료' : event.releaseRequestedAt ? '해제 대기' : event.lockActive ? '잠김' : '기록'}</td><td>{event.lockActive && canRelease && <button className="button secondary" disabled={release.isPending} onClick={() => release.mutate(event.id)}>웹에서 해제</button>}</td></tr>)}</tbody></table></div>}
  </section>
}
