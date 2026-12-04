import { api } from '../../api/client'

export interface AiActivityEvent {
  id: number
  eventKey: string
  macAddress: string
  groupId: number | null
  eventType: string
  observedAt: string
  hostname?: string | null
  processName?: string | null
  domain?: string | null
  searchTerm?: string | null
  lockActive: boolean
  releaseRequestedBy?: string | null
  releaseRequestedAt?: string | null
  agentReleasedAt?: string | null
}

export const aiActivityApi = {
  /** groupId가 null이면 전체 강의실 */
  events: async (groupId: number | null, range: { from?: string; to?: string } = {}): Promise<AiActivityEvent[]> => {
    const params = new URLSearchParams({ size: '500' })
    if (range.from) params.set('from', range.from)
    if (range.to) params.set('to', range.to)
    const result = await api.get<{ content?: AiActivityEvent[] } | AiActivityEvent[]>(`/ai-activity/classrooms${groupId == null ? '' : `/${groupId}`}?${params}`)
    return Array.isArray(result) ? result : result.content || []
  },
  release: (id: number) => api.post<AiActivityEvent>(`/ai-activity/${id}/release`, {}),
  /** macAddress가 없으면 강의실의 잠긴 PC를 모두 해제 */
  releaseClassroom: (groupId: number, macAddress?: string) => api.post<{ released: number }>(
    `/ai-activity/classrooms/${groupId}/release${macAddress ? `?macAddress=${encodeURIComponent(macAddress)}` : ''}`, {}),
}
