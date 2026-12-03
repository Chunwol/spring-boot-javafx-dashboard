# Classroom Exam Controls Implementation Plan

Spec: `docs/superpowers/specs/2026-12-04-classroom-exam-controls-design.md`
Base: `61a64f8` (deployed `codex/ai-activity-controls`), branch `Chunwol/threadfin`.

1. Backend data → verify: migrations PG V22 / SQLite V44 apply in the smoke test.
   - `classroom_groups.internet_lockdown_enabled`, singleton `exam_policy` (domains, processes, extra allowed addresses, warning title/message, version, updated_by/at), `pc_master.exam_lockdown_state/detail`.
2. Backend policy API `/api/v1/exam` → verify: unit tests for validation, integration test for permissions and heartbeat payload.
   - `GET/PUT /policy`, `GET /classrooms`, `PUT /classrooms/{id}`, `GET /classrooms/{id}/pcs`; `AI_POLICY_EDIT` for writes, any AI permission for reads.
   - Heartbeat sends `aiPolicy` (enabled, lists, warning copy) and `internetLockdown` (enabled, allowedAddresses); teacher PCs always disabled. Heartbeat stores reported `examLockdownState/Detail`.
   - `/ai-activity/classrooms/{id}` accepts optional `from`/`to`.
3. Agent → verify: unit tests for range planner and manager state machine; `:agent:test`.
   - `ExamFirewallPlanner` (allowlist → block ranges), `InternetLockdownManager` (single worker thread, apply/verify/release, 60 s verify, 10 min watchdog), embedded `exam-firewall.ps1` run via `-EncodedCommand` (no writable script file).
   - Lock UI reads `title`/`message` from the state file (falls back to built-in copy).
4. Web → verify: vitest + typecheck + build.
   - Revert Codex UI edits (router home redirect, AppShell nav entries, ClassroomSettingsPage, classroomSettings api, AiActivityPage).
   - New `/settings/exam` "시험 설정" page with tabs 강의실 제어 / 차단 정책 / 감지 기록, built only from existing classes. `/ai-activity` redirects there.
5. Real-PC check (not automatable here): apply/release on one designated PC with the teacher present before classroom use.
