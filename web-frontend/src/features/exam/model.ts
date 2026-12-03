import type { AiActivityEvent } from '../aiActivity/api'

export type BadgeTone = 'online' | 'running' | 'warning' | 'offline'
export interface StatusChip { tone: BadgeTone; label: string }

const LOCKDOWN_STATE_LABELS: Record<string, string> = {
  OFF: '꺼짐',
  APPLYING: '적용 중',
  ACTIVE: '차단 중',
  FAILED: '적용 실패',
  RELEASING: '해제 중',
  RELEASED_BY_WATCHDOG: '서버 연결 끊김으로 자동 해제',
  UNSUPPORTED: '지원하지 않는 OS',
  UNKNOWN: '보고 없음',
}

const LOCKDOWN_DETAIL_LABELS: Record<string, string> = {
  FIREWALL_SERVICE_STOPPED: 'Windows 방화벽 서비스가 실행되지 않습니다.',
  GPO_FIREWALL_DISABLED: '그룹 정책이 방화벽을 끄고 있습니다.',
  GPO_BLOCKS_LOCAL_RULES: '그룹 정책이 로컬 방화벽 규칙을 막고 있습니다.',
  PROFILE_DISABLED: '방화벽 프로필을 켜지 못했습니다.',
  RULE_MISSING: '차단 규칙이 없습니다.',
  RULE_MISMATCH: '차단 규칙이 최신 정책과 다릅니다.',
  RULE_REMOVE_FAILED: '차단 규칙을 지우지 못했습니다.',
  EXTERNAL_REACHABLE: '차단 후에도 외부 인터넷에 연결됩니다.',
  SNAPSHOT_INVALID: '복구용 방화벽 기록이 손상되었습니다.',
  EXAM_DIR_ACL_FAILED: '복구용 기록 폴더 권한을 설정하지 못했습니다.',
  SCRIPT_TIMEOUT: '방화벽 작업 시간이 초과되었습니다.',
  SCRIPT_NO_RESULT: '방화벽 작업 결과를 받지 못했습니다.',
  SCRIPT_TOO_LARGE: '차단 범위가 너무 많아 적용하지 못했습니다.',
}

const FAILED_STATES = new Set(['FAILED', 'UNSUPPORTED'])
const PENDING_STATES = new Set(['APPLYING', 'RELEASING', 'UNKNOWN', 'OFF'])

export function lockdownStateLabel(state?: string | null) {
  return LOCKDOWN_STATE_LABELS[state || 'UNKNOWN'] || state || '보고 없음'
}

export function lockdownDetailLabel(detail?: string | null) {
  if (!detail) return ''
  return LOCKDOWN_DETAIL_LABELS[detail] || detail
}

export function lockdownStateTone(state?: string | null): BadgeTone {
  if (state === 'ACTIVE') return 'online'
  if (state && FAILED_STATES.has(state)) return 'offline'
  if (state === 'RELEASED_BY_WATCHDOG') return 'warning'
  return 'running'
}

/**
 * 온라인 학생 PC가 보고한 상태로 강의실의 적용 현황을 요약한다.
 * 차단을 켠 강의실은 "차단 중"이 아닌 PC를, 끈 강의실은 아직 "꺼짐"이 아닌 PC를 눈에 띄게 보여 준다.
 */
export function lockdownSummary(enabled: boolean, states: Record<string, number>): StatusChip[] {
  const count = (predicate: (state: string) => boolean) =>
    Object.entries(states).filter(([state]) => predicate(state)).reduce((sum, [, value]) => sum + value, 0)
  const failed = count((state) => FAILED_STATES.has(state))
  const watchdog = count((state) => state === 'RELEASED_BY_WATCHDOG')
  const chips: StatusChip[] = []
  if (enabled) {
    const active = count((state) => state === 'ACTIVE')
    const pending = count((state) => PENDING_STATES.has(state))
    if (active) chips.push({ tone: 'online', label: `차단 중 ${active}` })
    if (pending) chips.push({ tone: 'running', label: `적용 대기 ${pending}` })
  } else {
    const releasing = count((state) => state === 'ACTIVE' || state === 'APPLYING' || state === 'RELEASING')
    if (releasing) chips.push({ tone: 'running', label: `해제 대기 ${releasing}` })
  }
  if (watchdog) chips.push({ tone: 'warning', label: `자동 해제 ${watchdog}` })
  if (failed) chips.push({ tone: 'offline', label: `실패 ${failed}` })
  return chips
}

/** 줄바꿈·쉼표로 구분한 입력을 정리한다. 형식 검증은 서버가 전체를 한 번에 한다. */
export function parseLines(text: string) {
  return [...new Set(text.split(/[\n,]/).map((line) => line.trim()).filter(Boolean))]
}

export function eventReason(event: AiActivityEvent) {
  if (event.eventType === 'LOCAL_AI_PROCESS') return `AI 프로그램 실행 · ${event.processName || '-'}`
  if (event.eventType === 'BROWSER_AI_DOMAIN') return `AI 사이트 접속 · ${event.domain || '-'}`
  if (event.eventType === 'SEARCH_QUERY') return `검색 · ${event.domain || '-'}`
  return event.eventType
}

export function eventStatus(event: AiActivityEvent): StatusChip {
  if (event.agentReleasedAt) return { tone: 'online', label: '해제 완료' }
  if (event.releaseRequestedAt) return { tone: 'running', label: '해제 대기' }
  if (event.lockActive) return { tone: 'offline', label: '잠김' }
  return { tone: 'warning', label: '기록' }
}
