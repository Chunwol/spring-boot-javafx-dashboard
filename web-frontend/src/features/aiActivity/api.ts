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
  events: async (groupId: number): Promise<AiActivityEvent[]> => {
    const result = await api.get<{ content?: AiActivityEvent[] } | AiActivityEvent[]>(`/ai-activity/classrooms/${groupId}?size=500`)
    return Array.isArray(result) ? result : result.content || []
  },
  release: (id: number) => api.post<AiActivityEvent>(`/ai-activity/${id}/release`, {}),
}
