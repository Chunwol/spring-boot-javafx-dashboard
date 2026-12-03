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
  events: async (groupId: number, range: { from?: string; to?: string } = {}): Promise<AiActivityEvent[]> => {
    const params = new URLSearchParams({ size: '500' })
    if (range.from) params.set('from', range.from)
    if (range.to) params.set('to', range.to)
    const result = await api.get<{ content?: AiActivityEvent[] } | AiActivityEvent[]>(`/ai-activity/classrooms/${groupId}?${params}`)
    return Array.isArray(result) ? result : result.content || []
  },
  release: (id: number) => api.post<AiActivityEvent>(`/ai-activity/${id}/release`, {}),
}
