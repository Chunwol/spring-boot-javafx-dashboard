import { apiBlob, apiRequest, getApiBaseUrl } from '../../api/client'
import type { PcExamStatus, ClassroomExamUpdate } from '../exam/api'
import type { HelpRequest, HelpRequestStatus } from '../helpDesk/api'
import type { RemoteControlSession, RemoteControlTicket } from '../remoteControl/api'

export interface TeacherPanelState {
  groupId: number
  name: string
  aiActivityEnabled: boolean
  internetLockdownEnabled: boolean
  usbBlockEnabled: boolean
  pcs: PcExamStatus[]
  records: TeacherRecord[]
  requests?: HelpRequest[]
  screen?: ClassroomScreen
}

export interface ClassroomScreen {
  locked: boolean
  lockMessage?: string | null
  noticeId?: number | null
  noticeText?: string | null
  noticeExpiresAt?: string | null
}

export interface TeacherRecord {
  id: number
  observedAt: string
  pcName: string
  type: string
  text?: string | null
}

const TOKEN_HEADER = 'X-Teacher-Panel-Token'

function request<T>(token: string, path: string, method = 'GET', body?: unknown) {
  return apiRequest<T>(`/teacher-panel${path}`, {
    method,
    headers: { [TOKEN_HEADER]: token },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
}

export type TeacherPowerAction = 'REBOOT' | 'SHUTDOWN' | 'WOL'

export const teacherPanelApi = {
  power: (token: string, action: TeacherPowerAction, macAddress?: string) => request<{ queued: number }>(token, '/power', 'POST', { action, macAddress }),
  allowControl: (token: string, sessionId: string) => request<void>(token, `/screens/${encodeURIComponent(sessionId)}/control`, 'POST'),
  login: (code: string, password: string) => apiRequest<{ token: string; groupId: number; name: string }>(
    '/teacher-panel/login', { method: 'POST', body: JSON.stringify({ code, password }) }),
  state: (token: string) => request<TeacherPanelState>(token, '/state'),
  update: (token: string, input: ClassroomExamUpdate) => request<TeacherPanelState>(token, '/classroom', 'PUT', input),
  screenLock: (token: string, locked: boolean, message?: string) => request<TeacherPanelState>(token, '/screen-lock', 'PUT', { locked, message }),
  notice: (token: string, text: string) => request<TeacherPanelState>(token, '/notice', 'POST', { text }),
  clearNotice: (token: string) => request<TeacherPanelState>(token, '/notice', 'DELETE'),
  reply: (token: string, id: number, reply: string, done: boolean) => request<HelpRequest>(token, `/requests/${id}/reply`, 'PUT', { reply, done }),
  setStatus: (token: string, id: number, status: HelpRequestStatus) => request<HelpRequest>(token, `/requests/${id}/status`, 'PUT', { status }),
  screenshot: (token: string, id: number) => apiBlob(`/teacher-panel/requests/${id}/screenshot`, { headers: { [TOKEN_HEADER]: token } }),
  release: (token: string, macAddress?: string) => request<{ released: number }>(
    token, `/release${macAddress ? `?macAddress=${encodeURIComponent(macAddress)}` : ''}`, 'POST'),
}

/** 화면 모니터링 타일이 쓰는 원격 화면 세션 API의 감독창 버전. */
export function teacherScreenSessions(token: string) {
  const path = (sessionId: string) => `/screens/${encodeURIComponent(sessionId)}`
  return {
    create: (macAddress: string) => request<RemoteControlSession>(token, '/screens', 'POST', { macAddress }),
    get: (sessionId: string) => request<RemoteControlSession>(token, path(sessionId)),
    ticket: (sessionId: string) => request<RemoteControlTicket>(token, `${path(sessionId)}/ticket`, 'POST'),
    close: (sessionId: string) => request<void>(token, path(sessionId), 'DELETE'),
  }
}

export function closeTeacherScreensOnPageExit(sessionIds: string[], token: string) {
  if (!sessionIds.length) return
  void fetch(`${getApiBaseUrl()}/teacher-panel/screens/batch-close`, {
    method: 'POST',
    headers: { [TOKEN_HEADER]: token, 'Content-Type': 'application/json' },
    body: JSON.stringify({ sessionIds }),
    keepalive: true,
  }).catch(() => undefined)
}
