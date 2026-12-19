import { api, apiRequest } from '../../api/client'

export type HelpCategory = 'BROKEN' | 'INCONVENIENCE' | 'OTHER'
export type HelpRequestStatus = 'OPEN' | 'DONE'

export interface HelpRequest {
  id: number
  macAddress: string
  pcName?: string | null
  ipAddress?: string | null
  groupId?: number | null
  groupName?: string | null
  source: 'STUDENT' | 'AUTO'
  category: string
  categoryLabel: string
  faultCode?: string | null
  message: string
  status: HelpRequestStatus
  createdAt: string
  resolvedAt?: string | null
  resolvedBy?: string | null
}

export interface HelpLaunchInfo {
  pcName?: string | null
  classroomName?: string | null
}

const post = <T,>(path: string, body: unknown) => apiRequest<T>(`/help-desk${path}`, { method: 'POST', body: JSON.stringify(body) })

/** 학생 PC 문의 화면용. 로그인 없이 바탕화면 아이콘이 준 1회용 코드로 인증한다. */
export const helpDeskStudentApi = {
  session: (code: string) => post<HelpLaunchInfo>('/session', { code }),
  submit: (code: string, category: HelpCategory, message: string) => post<{ id: number }>('/submit', { code, category, message }),
}

export const helpDeskApi = {
  list: (status?: HelpRequestStatus) => api.get<HelpRequest[]>(`/help-desk/requests?limit=300${status ? `&status=${status}` : ''}`),
  setStatus: (id: number, status: HelpRequestStatus) => api.put<HelpRequest>(`/help-desk/requests/${id}/status`, { status }),
}
