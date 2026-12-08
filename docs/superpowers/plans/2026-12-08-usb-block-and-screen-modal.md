# USB 외장 드라이브 차단 · 학생 PC 화면 확대 모달 · 감독창 아이콘 Implementation Plan

> **For agentic workers:** Implementing inline per user approval ("승인할게 실제 개발도 들어가"). Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add per-classroom USB external storage blocking (with ON/OFF anti-tangle & SCMATE consistency), student PC tile click-to-zoom view-only modal in both TeacherPanel and ClassroomScreenWall, and a custom multi-size desktop shortcut icon for the teacher panel.

**Architecture:** Extend `ClassroomGroup`, `PcMaster`, `ExamClassroomService`, `ExamController`, `TeacherPanelController`, and `HeartbeatService` following the exact `internetLockdown` pattern. Add `UsbBlockManager` + `exam-usb-block.ps1` and `teacher-panel.ico` extraction in `agent` (bump to `1.1.82`). Extend `RemoteControlDialog(mode="view")` to accept injected `sessions` + optional `headerActions`, wire tile click in `ScreenWallTile`/`ClassroomScreenWall`/`TeacherPanelPage`, and add USB block toggles/status columns in `ExamSettingsPage` and `TeacherPanelPage`.

**Tech Stack:** Spring Boot (Java 25, JPA, Flyway PostgreSQL + SQLite), Windows Agent (Java + PowerShell), React + TypeScript + Vite + Vitest.

**Spec:** `docs/superpowers/specs/2026-12-08-usb-block-and-screen-modal-design.md`

## Global Constraints
- Teacher PCs (`role == TEACHER`) are ALWAYS excluded from USB blocking (`usbBlock.enabled == false`).
- USB blocking blocks USBSTOR/UASPStor removable disks and WPD/MTP devices, immediately disables already-plugged USB storage/WPD devices, NEVER touches internal system/boot disks or HID/mouse/keyboard/audio/camera devices, and restores without reboot on Release.
- ON/OFF anti-tangle: level-triggered `desired`, single-threaded serialized `reconcile()` with post-action re-check if `desired` changed mid-flight, idempotent original `Start` preservation (never save `4` as original), leftover detection without snapshot file, 10-minute server-offline watchdog (`RELEASED_BY_WATCHDOG`).
- Enlarged screen modal MUST remain strictly view-only (`mode="view"`).
- No AI signatures in git commits.

---

### Task 1: Backend DB Migrations, Entities, Services, Controllers, Heartbeat & Tests
- [ ] Add `V26__usb_storage_block.sql` (PostgreSQL) and `V48__usb_storage_block.sql` (SQLite)
- [ ] Add `usbBlockEnabled` to `ClassroomGroup`, `examUsbBlockState`/`examUsbBlockDetail` to `PcMaster` and `HeartbeatDto`
- [ ] Extend `ExamClassroomService`, `ExamController`, `TeacherPanelController`, `ExamPolicyService`, and `HeartbeatService`
- [ ] Add/update backend unit & integration tests and run Gradle tests

### Task 2: Windows Agent `UsbBlockManager`, `exam-usb-block.ps1`, Heartbeat Integration & Tests
- [ ] Create `agent/src/main/resources/exam-usb-block.ps1` with Status/Apply/Release, internal-disk exclusion, marker + snapshot, and PnP disable/re-enable
- [ ] Create `agent/src/main/java/com/example/agent/exam/UsbBlockManager.java` with level-triggered reconcile loop, mid-flight change re-check, 60s periodic verification, and 10m watchdog
- [ ] Wire `UsbBlockManager` into `HeartbeatSender` (report `examUsbBlockState`/`examUsbBlockDetail`, consume `usbBlock` response)
- [ ] Write `UsbBlockManagerTest` covering apply, release, rapid ON/OFF re-convergence, leftover recovery without snapshot, and watchdog release; verify PowerShell syntax

### Task 3: Teacher Panel Custom Desktop Shortcut Icon & Agent Version Bump (`1.1.82`)
- [ ] Generate multi-size `agent/src/main/resources/teacher-panel.ico` (16/32/48/256px PNG-in-ICO)
- [ ] Update `TeacherPanelEntry` to extract `teacher-panel.ico` to `%ProgramData%\PCAgent\teacher-panel.ico` and set `$link.IconLocation` & `$link.Description`
- [ ] Update `TeacherPanelEntryTest` and bump agent version to `1.1.82` in `agent/build.gradle`

### Task 4: Frontend USB Block UI & Student PC Tile Click-to-Zoom Modal
- [ ] Update `exam/api.ts`, `exam/model.ts`, `teacherPanel/api.ts`, `ExamSettingsPage.tsx`, `TeacherPanelPage.tsx` for `usbBlockEnabled` & `usbBlockStates`/`usbBlockState`
- [ ] Update `RemoteControlDialog.tsx` to accept `sessions?: ScreenSessions`, `onPageExitClose?: (sessionId: string) => void`, and `headerActions?: ReactNode`
- [ ] Update `ScreenWallTile`, `ClassroomScreenWall.tsx`, `screen-wall.css`, and `TeacherPanelPage.tsx` so clicking a student PC tile opens a view-only enlarged modal (with inner-modal ESC handling and optional AI lock release in `/teacher`)
- [ ] Update/add Vitest tests (`ExamSettingsPage.test.tsx`, `TeacherPanelPage.test.tsx`, `ClassroomScreenWall.test.tsx`, `RemoteControlDialog.test.tsx`) and run full frontend test + typecheck + build

### Task 5: Full Verification & KnowledgeHub Session/Brief Update
- [ ] Run backend, agent, and frontend verification commands and record exact results
- [ ] Create KnowledgeHub session note and update `10_Projects/Briefs/교실 PC 관리.md`
