# AI Activity Controls Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans. Steps use checkbox syntax for tracking.

**Goal:** Detect AI browser visits and local AI processes, block configured AI domains, restore server-owned lock state after reboot, and expose permission-gated review/release plus dashboard screen viewing.

**Architecture:** The Windows agent polls Chrome/Edge History DBs read-only, applies a server-provided domain/process policy, and reports deduplicated events. The backend persists events and lock state and returns active lock/policy data through heartbeat; the React web UI uses existing per-user feature permissions and the existing remote viewer.

**Tech Stack:** Java 25, Spring Boot/JPA, PostgreSQL migrations, React 19/TypeScript/Vite, Windows PowerShell/Win32 where agent integration requires it.

**Spec:** `docs/superpowers/specs/2026-12-03-ai-activity-controls-design.md`

## Progress update · 2026-12-03

Implemented in isolated branch `codex/ai-activity-controls`:

- Classroom policy on/off, permission choices (`AI_ACTIVITY_VIEW`, `AI_LOCK_RELEASE`, `AI_POLICY_EDIT`), backend enforcement, audit events, history/event pages, web release, and dashboard screen-view priority.
- Agent Chrome/Edge History polling and allowlisted search query events, hosts marker updates, configured local process termination, server event retry queue, heartbeat lock restoration, and an interactive-session warning/input-block helper.
- PostgreSQL/SQLite migrations and version 1.1.71 manual/update package integration.

Local verification passed: agent 108 tests, backend 314 unit tests, frontend production build, PowerShell parser, and manual package verification. The 315 PC, deployed server, live migration, reboot restore, and actual Windows input blocking have not been verified. Do not report a classroom rollout as complete. Remaining work and evidence are tracked in the KnowledgeHub session `2026-12-03-190418-Pelmon-AI활동감지-구현진행`.

## Global Constraints

- Account creation and permission assignment remain in the existing user management flow.
- No browser extension, TLS interception, page-body or prompt capture.
- AI monitoring/enforcement is enabled independently per classroom; disabling it does not release an existing lock.
- Chrome and Edge standard profiles are in scope; private browsing is not guaranteed.
- Server storage is authoritative for uncleared locks; local state is not authoritative across recovery boots.
- Hosts updates may only change the agent-owned marker section.
- Do not claim classroom rollout from local tests/builds.

## Review Focus

- Browser History DB locked, missing, multiple profiles, deleted rows, and repeated polling must not crash or duplicate events.
- URL host normalization must reject suffix confusion (e.g. `evilchatgpt.com`) and handle subdomains consistently.
- Hosts file updates must preserve all bytes/lines outside the owned marker section and safely recover malformed/missing sections.
- Server disconnect at boot must not clear a previously active lock; duplicate reports must be idempotent.
- Permission checks must be enforced by backend APIs as well as hidden/disabled UI controls.
- Moving a PC between classrooms or toggling a classroom policy must not apply another room's policy or silently release a lock.

## File Map (refine against repository patterns during implementation)

- Agent: new browser-history reader, URL/domain matcher, hosts policy writer, AI process monitor, event queue/client, lock-window controller; heartbeat DTO handling.
- Backend: AI activity/lock entities, repository/service/controller, Flyway PostgreSQL and SQLite migration if SQLite is supported in current backend tests, agent event/state API, permission enum/guard, tests.
- Web: permission type/options, API client, per-classroom policy toggle, AI activity view and release action, dashboard screen-view entry, focused component tests.
- Docs: agent policy configuration and staged classroom rollout procedure.

### Task 1: Lock down policy and event contracts

- [ ] Define normalized DTOs for policy (blocked domains, process names), activity event (stable event key, PC id, type, observed time, hostname/process name, optional search term), lock state, and release acknowledgement.
- [ ] Define classroom policy DTO/state with enabled flag and monotonic policy version; define room reassignment behavior as “fetch policy for newly resolved group before enforcement.”
- [ ] Specify allowlisted search providers and query parameter names; strip fragments and omit arbitrary full URLs from persisted records.
- [ ] Add shared contract tests for serialization and hostname matching including subdomains and deceptive suffixes.

### Task 2: Browser history collection

- [ ] Implement read-only Chrome/Edge profile discovery and history DB snapshot/consistent read.
- [ ] Track per-profile high-water cursor with deduplication; tolerate locked/missing/corrupt DBs and deleted/rewritten history.
- [ ] Extract host and only allowlisted search-query fields; emit events without page content.
- [ ] Verify supported profile paths and no mutation of browser databases.

### Task 3: Domain blocking policy

- [ ] Implement owned hosts marker reconciliation with tests proving unrelated entries remain byte-for-byte unchanged.
- [ ] Apply policy on agent startup and refresh; flush DNS cache only through the existing privileged agent path.
- [ ] Report apply status and errors to server; never display policy as active after a failed write.

### Task 4: Local AI process policy

- [ ] Add configured executable/process-name matching using existing OSHI process inventory.
- [ ] Emit idempotent process-start events and terminate only exact configured matches when enforcement is enabled.
- [ ] Add tests for case, executable suffix/path, PID reuse, and missing process metadata.

### Task 5: Durable backend event and lock state

- [ ] Add migration, entities, repositories and service for activity events, active lock per PC, and release audit.
- [ ] Persist AI feature enablement per classroom with default disabled and auditable admin changes; add endpoints guarded by existing classroom-settings permission.
- [ ] Add authenticated agent event submission and state/policy synchronization endpoints.
- [ ] Make event ingestion and lock creation idempotent; ensure a duplicate cannot reopen a released old event.
- [ ] Include active lock and policy version in heartbeat response or agent sync response.
- [ ] Preserve the existing heartbeat response contract (`{"command": ...}`) while adding `aiPolicy` and `activeAiLock` fields; add controller/service compatibility tests.
- [ ] Add authorization, duplicate, transition, migration and reconnect tests.

### Task 6: Agent lock lifecycle

- [ ] On AI event, persist server lock before presenting the local warning; queue retry if server is unreachable.
- [ ] On agent startup/reconnect, fetch authoritative state before dismissing/allowing the session; restore uncleared lock.
- [ ] Implement warning UI with reason, room/PC, timestamp and office contact text; keep across desktop/session restart where agent architecture permits.
- [ ] Apply/remove supported input blocking and report actual state; present OS escape limitations honestly.
- [ ] Process authorized release command, dismiss lock UI, then acknowledge completion to server.
- [ ] Add lifecycle tests for server unavailable, reboot/reconnect, pending release and duplicate commands.

### Task 7: Permission selection and API enforcement

- [ ] Add `AI_ACTIVITY_VIEW` and `AI_LOCK_RELEASE` to backend enum, frontend types/options, serialization and permission guard.
- [ ] Require view permission for logs/status and release permission for unlock mutation.
- [ ] Verify user management can assign and reload the new values; preserve existing users and admin behavior.

### Task 8: Activity and dashboard UI

- [ ] Add per-classroom enable/disable control under classroom settings, show current policy version/application status, and require confirmation before disabling monitoring.
- [ ] Add classroom/PC/date filters and event/lock status display under AI activity view.
- [ ] Gate release action by permission; show pending vs agent-confirmed completion and audit actor/time.
- [ ] Add first-dashboard remote screen viewer entry when `REMOTE_SCREEN_VIEW` is present, reusing current viewer API/dialog.
- [ ] Add UI tests for permissions, filters, release states and screen viewer entry.
- [ ] Add tests that disabled classrooms stop new enforcement, room reassignment refreshes policy, and disabling does not release a lock.

### Task 9: Integrated verification and handoff

- [ ] Run focused agent/backend/frontend tests and module builds.
- [ ] Package agent and confirm config defaults are inert until an explicit policy is enabled.
- [ ] Prepare a single-PC validation checklist: browser visit, domain resolution block, process run, server event, lock, reboot restore, authorized web release, agent acknowledgement, screen viewer.
- [ ] Record any unsupported OS/browser behavior and distinguish code verification from live classroom deployment.
- [ ] Update the KnowledgeHub session note and classroom-dashboard brief with actual verified status.

