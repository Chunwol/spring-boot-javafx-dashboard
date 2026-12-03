import { describe, expect, it } from 'vitest'
import { eventReason, eventStatus, lockdownDetailLabel, lockdownSummary, parseLines } from './model'

describe('exam model', () => {
  it('summarizes an enabled lockdown by applied, pending and failed PCs', () => {
    expect(lockdownSummary(true, { ACTIVE: 37, APPLYING: 1, UNKNOWN: 1, FAILED: 1 })).toEqual([
      { tone: 'online', label: '차단 중 37' },
      { tone: 'running', label: '적용 대기 2' },
      { tone: 'offline', label: '실패 1' },
    ])
  })

  it('shows only PCs that still need to release when lockdown is off', () => {
    expect(lockdownSummary(false, { OFF: 40 })).toEqual([])
    expect(lockdownSummary(false, { OFF: 38, ACTIVE: 2 })).toEqual([{ tone: 'running', label: '해제 대기 2' }])
  })

  it('surfaces watchdog releases', () => {
    expect(lockdownSummary(true, { RELEASED_BY_WATCHDOG: 3 })).toEqual([{ tone: 'warning', label: '자동 해제 3' }])
  })

  it('splits pasted lists into unique trimmed lines', () => {
    expect(parseLines(' chatgpt.com\nclaude.ai, chatgpt.com\n\n')).toEqual(['chatgpt.com', 'claude.ai'])
  })

  it('translates firewall detail codes and keeps unknown text', () => {
    expect(lockdownDetailLabel('GPO_BLOCKS_LOCAL_RULES')).toContain('그룹 정책')
    expect(lockdownDetailLabel('ERROR: access denied')).toBe('ERROR: access denied')
  })

  it('describes detection events', () => {
    const base = { id: 1, eventKey: 'k', macAddress: 'm', groupId: 1, observedAt: '2026-12-04T09:00:00', lockActive: true }
    expect(eventReason({ ...base, eventType: 'BROWSER_AI_DOMAIN', domain: 'chatgpt.com' })).toBe('AI 사이트 접속 · chatgpt.com')
    expect(eventStatus({ ...base, eventType: 'LOCAL_AI_PROCESS' })).toEqual({ tone: 'offline', label: '잠김' })
    expect(eventStatus({ ...base, eventType: 'LOCAL_AI_PROCESS', lockActive: false, releaseRequestedAt: 'x' }).label).toBe('해제 대기')
  })
})
