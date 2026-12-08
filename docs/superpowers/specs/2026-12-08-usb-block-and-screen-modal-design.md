# USB 외장 드라이브 차단 · 학생 PC 화면 확대 모달 · 감독창 아이콘 설계

## 1. 목표와 범위

315호를 포함한 시험 운영 강의실에서 사용할 세 가지 기능을 기존 공통 구조에 맞춰 추가한다.

1. **USB 외장 드라이브 연결 차단 (`usbBlockEnabled`)**
   - 강의실별 시험 스위치로 제공하며(기본값 `false`), 웹 관리자(`/settings/exam`)와 교수PC 시험 감독창(`/teacher`) 양쪽에서 켜고 끌 수 있다.
   - 교사 PC(`role == TEACHER`)는 정책 대상에서 제외한다(교수 PC는 시험 파일용 USB를 계속 사용).
   - 학생 PC에서 차단 대상은 **USB 메모리·외장하드(USBSTOR/UASPStor)**와 **휴대폰 파일 전송(MTP/WPD)**이다. USB 키보드·마우스·헤드셋·오디오·웹캠 등 입력/오디오 장치는 정상 동작해야 한다.
   - 스위치를 켜면 **이미 꽂혀 있는 USB 저장장치·휴대폰 저장소도 즉시 비활성화**하고, 끄면 **재부팅 없이 다시 인식**되도록 복구한다.
   - 서버와 10분 이상 통신이 끊기면 자동 해제되는 워치독 안전장치를 둔다.
2. **학생 PC 타일 클릭 시 모달로 크게 보기**
   - 교수PC 감독창(`/teacher`)과 웹 관리자 강의실 `화면 모니터링(ClassroomScreenWall)` 양쪽의 학생 PC 화면 타일(`ScreenWallTile`)을 클릭하면 큰 모달로 해당 PC 화면을 띄운다.
   - 모달은 기존 `보기와 제어를 구분한다` 원칙에 따라 **보기 전용(view-only)**으로 동작한다(키보드·마우스·파일 전송·클립보드 입력 차단).
   - 기존 `RemoteControlDialog(mode="view")`를 재사용해 화면 맞춤/1:1, 듀얼 모니터 전환, 전체화면, 다시 연결을 지원한다.
3. **교수PC 바탕화면 `시험 감독` 바로가기 아이콘 개선**
   - 기존 Edge 기본 아이콘 대신, 관제/시험 감독을 직관적으로 알아볼 수 있는 전용 `.ico` 아이콘을 에이전트 리소스로 포함해 `시험 감독.lnk`에 적용한다.

---

## 2. 기능별 상세 설계

### 2.1 USB 외장 드라이브 연결 차단

#### DB 마이그레이션
- PostgreSQL: `backend/src/main/resources/db/pgmigration/V26__usb_storage_block.sql`
- SQLite: `backend/src/main/resources/db/migration/sqlite/V48__usb_storage_block.sql`
- 추가 컬럼:
  - `classroom_groups.usb_block_enabled BOOLEAN NOT NULL DEFAULT FALSE` (SQLite: `INTEGER NOT NULL DEFAULT 0`)
  - `pc_master.exam_usb_block_state VARCHAR(32)`
  - `pc_master.exam_usb_block_detail VARCHAR(255)`

#### 백엔드 계약
- `ClassroomGroup`: `boolean usbBlockEnabled` 추가.
- `PcMaster` & `HeartbeatDto`: `examUsbBlockState`, `examUsbBlockDetail` 추가.
- `ExamClassroomService`:
  - `ClassroomExamSummary`에 `boolean usbBlockEnabled`, `Map<String, Integer> usbBlockStates` 추가.
  - `PcExamStatus`에 `String usbBlockState`, `String usbBlockDetail` 추가.
  - `update(...)`에 `Boolean usbBlockEnabled` 인자 추가, 변경 시 감사 로그 `USB_BLOCK_CHANGED` 기록.
- `ExamController` (`/api/v1/exam/classrooms/{groupId}`): 요청 바디에 `usbBlockEnabled` 추가.
- `TeacherPanelController` (`/api/v1/teacher-panel/state`, `PUT /api/v1/teacher-panel/classroom`): `State`와 `ClassroomUpdate`에 `usbBlockEnabled` 추가.
- `HeartbeatService`:
  - 하트비트 수신 시 `examUsbBlockState`, `examUsbBlockDetail` 변경 감지 및 저장.
  - 하트비트 응답에 `usbBlock: { "enabled": boolean }` 추가. 학생 PC(`policyTarget == true`)이고 `examGroup.isUsbBlockEnabled()`일 때만 `true`, 교사 PC 및 미배정 PC는 항상 `false`.

#### Windows 에이전트 (`UsbBlockManager` + `exam-usb-block.ps1`)
기존 `InternetLockdownManager`와 동일한 비동기 단일 작업 스레드·주기 검증·워치독 패턴을 따른다.

- **클래스:** `agent/src/main/java/com/example/agent/exam/UsbBlockManager.java`
- **리소스 스크립트:** `agent/src/main/resources/exam-usb-block.ps1`
- **스냅샷 경로:** `C:\ProgramData\PCAgent\exam-usb-snapshot.json`
- **상태 값:** `OFF`, `APPLYING`, `ACTIVE`, `RELEASING`, `RELEASED_BY_WATCHDOG`, `FAILED`, `UNSUPPORTED`
- **주기 및 워치독:** 60초마다 상태 검증·재적용, 마지막 하트비트 성공 후 10분 경과 시 자동 `Release` 후 `RELEASED_BY_WATCHDOG` 보고.
- **PowerShell 동작 (`Action`: `Status` | `Apply` | `Release`):**
  - **서비스 차단:** `HKLM:\SYSTEM\CurrentControlSet\Services\USBSTOR` 및 `UASPStor`의 `Start` 값을 `4`(Disabled)로 설정. 최초 적용 시 원래 값(보통 `3`)을 스냅샷에 저장.
  - **정책 레지스트리:** `HKLM:\SOFTWARE\Policies\Microsoft\Windows\RemovableStorageDevices` 아래 두 클래스 GUID에 `Deny_All = 1` (DWORD) 설정:
    - `{53f5630d-b6bf-11d0-94f2-00a0c91efb8b}` (이동식 디스크)
    - `{6ac27878-a6fa-4155-ba85-f98f491d4f33}` (WPD / 스마트폰 MTP·PTP)
  - **이미 꽂힌 장치 즉시 차단:**
    - USB 저장 디스크: `Get-Disk | Where-Object { $_.BusType -eq 'USB' }`로 시스템 내장 디스크(SATA/NVMe/RAID)를 원천 제외한 뒤, 매칭되는 PnP 인스턴스(`USBSTOR\*` 또는 `SCSI\*` USB 브리지)와 활성 `WPD` 클래스 PnP 장치(`Get-PnpDevice -Class WPD -Status OK`)를 수집한다.
    - 수집한 `InstanceId` 목록을 스냅샷의 `disabledInstanceIds`에 병합 저장하고 `Disable-PnpDevice -InstanceId $id -Confirm:$false` 실행.
    - 키보드(`HIDClass`, `Keyboard`), 마우스(`Mouse`), 오디오/헤드셋(`AudioEndpoint`, `MEDIA`), 웹캠(`Camera`, `Image`)은 절대 건드리지 않는다.
  - **해제(`Release`):**
    1. 정책 레지스트리의 두 GUID 키 제거(상위 키가 비어 있으면 유지하거나 정리).
    2. `USBSTOR`, `UASPStor`의 `Start`를 스냅샷 원래 값(없으면 `3`)으로 복원.
    3. 스냅샷에 기록된 `disabledInstanceIds` 각각에 대해 `Enable-PnpDevice -InstanceId $id -Confirm:$false` 실행(이미 분리된 장치 오류는 무시).
    4. 스냅샷 파일 삭제 및 `state: "OFF"` 반환.
  - **검증(`Status`):** 정책 키·서비스 `Start=4`·새로 꽂힌 활성 USB 저장/WPD 장치 존재 여부를 검사해, 하나라도 풀렸으면 `Apply`를 재실행한다.
- **HeartbeatSender 연동:**
  - 하트비트 요청 바디에 `examUsbBlockState`, `examUsbBlockDetail` 포함.
  - 하트비트 응답의 `usbBlock` 노드를 `usbBlockManager.onHeartbeatPolicy(...)`로 전달.

#### 웹 프론트엔드
- `web-frontend/src/features/exam/api.ts`: `ClassroomExamSummary`, `PcExamStatus`, `ClassroomExamUpdate`에 `usbBlockEnabled`, `usbBlockStates`, `usbBlockState`, `usbBlockDetail` 추가.
- `web-frontend/src/features/exam/model.ts`: `toggleDialogCopy`에 `usbBlockEnabled` 확인 문구 추가(켜기: 학생 PC의 USB 메모리·외장하드·휴대폰 저장소 차단 및 이미 꽂힌 드라이브 즉시 비활성화 안내, 키보드·마우스 정상 동작 안내 / 끄기: 재부팅 없이 다시 인식 안내).
- `web-frontend/src/pages/ExamSettingsPage.tsx`:
  - 강의실 테이블에 `USB 차단` 스위치 컬럼과 `USB 적용 현황` 배지 추가.
  - PC별 상세 테이블에 `USB 차단` 상태·상세 컬럼 추가.
- `web-frontend/src/features/teacherPanel/api.ts` & `web-frontend/src/pages/TeacherPanelPage.tsx`:
  - `TeacherPanelState`에 `usbBlockEnabled` 추가, 상단 제어 바에 `USB 차단` 스위치 카드 추가.

---

### 2.2 학생 PC 클릭 시 모달로 크게 보기

- **세션 공유 구조:** 백엔드 `RemoteControlSessionService`는 이미 PC당 단일 VNC 스트림에 최대 5명의 뷰어(`maxViewersPerPc = 5`, `maxViewerSessions = 192`)를 공유할 수 있다. 따라서 타일이 연결 중인 PC를 클릭해 확대 모달을 열면 기존 스트림에 고화질 뷰어 세션이 즉시 붙고, 모달을 닫아도 뒤쪽 타일은 끊기지 않는다.
- **`ScreenWallTile` (`ClassroomScreenWall.tsx`):**
  - `onSelect?: (pc: PcStatus) => void` prop 추가.
  - 연결 가능한 PC(`canStartScreenWallPc(pc)`)이고 `onSelect`가 주어지면 타일을 클릭 가능하게 표시(`cursor: pointer`, 헤더에 확대 아이콘 표시, 키보드 `Enter`/`Space` 지원).
  - 내부 `다시 연결` 버튼과 `TeacherPanelPage`의 `잠금 해제` 버튼은 `event.stopPropagation()`으로 모달 열림을 막는다.
- **`RemoteControlDialog` (`RemoteControlDialog.tsx`):**
  - `sessions?: ScreenSessions` prop 추가(기본값은 기존 관리자 `accountSessions`).
  - `onCloseOnPageExit` 처리는 주입된 `sessions`에 맞춰 안전하게 동작(관리자 세션은 기존 `closeRemoteControlSessionOnPageExit`, 감독창 세션은 `closeTeacherScreensOnPageExit`).
  - 선택적 `headerActions?: ReactNode` prop 추가(감독창에서 AI 잠금 중인 학생 PC를 크게 볼 때 모달 헤더에서 바로 `잠금 해제` 가능).
  - `mode="view"`에서는 기존과 동일하게 입력·클립보드 전송·파일 전송 UI를 숨기고 `viewOnly = true`를 강제한다.
- **`ClassroomScreenWall.tsx` & `TeacherPanelPage.tsx`:**
  - `selectedPc: PcStatus | null` 상태 추가.
  - 타일 클릭 시 `RemoteControlDialog(pc={selectedPc}, mode="view", sessions={...}, onClose={() => setSelectedPc(null)})` 렌더.
  - `ClassroomScreenWall`에서 확대 모달이 열린 상태일 때 `ESC` 키는 바깥 `ClassroomScreenWall`이 아니라 안쪽 확대 모달만 닫도록 `useDialogFocus` 활성화 조건을 제어한다.

---

### 2.3 교수PC 바탕화면 `시험 감독` 바로가기 아이콘 개선

- **아이콘 자산:** `agent/src/main/resources/teacher-panel.ico` (16×16, 32×32, 48×48, 256×256 멀티 해상도 PNG-in-ICO).
  - 짙은 네이비·인디고 둥근 사각형 배경 위에 흰색 모니터 프레임과 방패/체크(또는 감독 눈) 심볼을 배치해 Windows 바탕화면에서 밝은/어두운 배경 모두 또렷하게 보이도록 구성.
- **적용 경로 (`TeacherPanelEntry.java`):**
  - `apply(true)` 시 클래스패스의 `teacher-panel.ico`를 `C:\ProgramData\PCAgent\teacher-panel.ico`로 복사(항상 최신 리소스로 덮어쓰기, 권한/디렉터리 생성 포함).
  - `shortcutScript(int port, String iconPath)`에서 `$link.IconLocation = "$iconPath,0"` 및 `$link.Description = '시험 감독'` 설정.
  - `apply(false)` 시 기존대로 `시험 감독.lnk` 삭제.

---

## 3. ON/OFF 꼬임 방지 및 SCMATE(매부팅복구·운영자모드) 정합성 설계

USB 차단은 레지스트리·서비스·PnP 장치 상태를 함께 다루므로, 빠른 연속 토글·비정상 재부팅·SCMATE 모드 전환 시 상태가 꼬이지 않도록 아래 6가지 원칙을 강제한다.

1. **Level-Triggered(최종 상태 수렴) + 재조정 루프**
   - 에이전트는 "ON 명령 / OFF 명령" 이벤트를 쌓지 않고, 매 하트비트가 내려주는 최신 `desired`(boolean) 값만 갱신한다.
   - `UsbBlockManager.reconcile()`는 단일 스레드에서 직렬 실행되며, `Apply` 또는 `Release` 실행 도중 `desired` 값이 바뀌었으면 작업이 끝나자마자 **즉시 한 번 더 `reconcile()`를 실행**해 최신 상태로 수렴시킨다. (웹 관리자·교수PC 감독창 동시 클릭이나 1초 간격 ON→OFF→ON 전환에도 꼬이지 않음.)
2. **원래 값 오염 방지 (Idempotent Snapshot)**
   - 스냅샷(`C:\ProgramData\PCAgent\exam-usb-snapshot.json`)과 보조 레지스트리 마커(`HKLM:\SOFTWARE\PCAgent\ExamUsbBlock`)에 `OriginalUsbstorStart`, `OriginalUaspStart`를 기록한다.
   - 이미 스냅샷/마커가 존재할 때 `Apply`가 재실행되더라도 원래 `Start` 값은 절대 덮어쓰지 않는다.
   - 최초 기록 시에도 현재 서비스 `Start` 값이 이미 `4`(Disabled)라면 `4`를 원래 값으로 저장하지 않고 Windows 기본값 `3`(Manual/Demand)으로 저장한다.
3. **스냅샷 유실 대비 (운영자 모드·비정상 종료·오염된 BASELINE 복구)**
   - `Status`는 스냅샷 파일 존재 여부만 보지 않고, **① 스냅샷 파일 ② `HKLM:\SOFTWARE\PCAgent\ExamUsbBlock` 마커 ③ `RemovableStorageDevices`의 두 차단 GUID 키 ④ `USBSTOR`/`UASPStor`의 `Start == 4` ⑤ 비활성화(`Status == Error` / `Problem == 22`)된 USBSTOR·WPD PnP 장치**를 모두 검사한다.
   - 따라서 운영자 모드에서 ON 상태로 재부팅됐거나, 스냅샷이 유실됐거나, 실수로 ON 상태가 BASELINE에 저장됐더라도 서버 스위치가 `OFF`인 상태로 하트비트를 받으면 첫 `reconcile()`에서 잔여 흔적을 감지해 즉시 `Release`를 실행한다.
4. **매부팅복구(PROTECTED/RESTART) 모드 동작**
   - 재부팅 시 디스크와 레지스트리가 깨끗한 BASELINE으로 돌아가므로:
     - 서버가 `ON` 유지 중이면: 부팅 후 첫 하트비트 수신 즉시 `Apply` 실행 → 차단 재적용(`ACTIVE`).
     - 서버가 `OFF`이면: 첫 `Status`에서 잔여물 없음 확인 → `leftoverChecked = true`로 전환해 이후 `OFF` 동안 PowerShell을 전혀 호출하지 않음.
5. **운영자 모드(OPERATOR) 동작 및 서버 단절 워치독**
   - 운영자 모드에서는 디스크 변경이 재부팅 후에도 유지된다.
   - 재부팅 후 서버에 연결되면 최신 `usbBlock.enabled`에 맞춰 자동 수렴(`ON`이면 유지/재검증, `OFF`이면 즉시 `Release`).
   - 만약 운영자 모드에서 차단 `ON` 상태로 서버 연결이 10분 이상 끊기면 워치독이 자동 `Release`를 실행하고 `RELEASED_BY_WATCHDOG`를 기록해 PC가 영구 차단 상태로 고립되는 것을 막는다.
   - 첫 하트비트 이전에는 기존 차단을 성급히 풀지 않되, 부팅 후 10분간 서버에 끝내 연결되지 않으면 워치독이 잔여 차단을 자동 해제한다.
6. **해제 시 PnP 장치 완전 복구**
   - `Release`는 정책 키 삭제 및 `USBSTOR`/`UASPStor` `Start` 원복을 먼저 수행한 뒤, 스냅샷의 `disabledInstanceIds`뿐 아니라 현재 `USBSTOR\*`·`WPD` 중 비활성화(Disabled) 상태인 장치도 함께 `Enable-PnpDevice`로 재활성화한다.
   - 이미 물리적으로 뽑힌 장치에 대한 `Enable-PnpDevice` 오류는 무시하고 나머지 장치와 스냅샷 정리를 끝까지 완료한다.

---

## 4. 오류 처리 및 주의사항

- **내부 디스크 보호:** `exam-usb-block.ps1`는 `BusType -eq 'USB'`와 `Class -eq 'WPD'` 필터를 조합하고, `Get-Disk`의 시스템/부팅 디스크(`IsSystem -or IsBoot`)는 명시적으로 제외한다.
- **알약(백신) 호환:** `hosts` 파일이나 서명 없는 드라이버 설치를 쓰지 않고, Windows 표준 정책 레지스트리와 `PnPDevice` cmdlet만 사용한다.
- **버전 및 배포:** 에이전트 변경이 포함되므로 구현 완료 후 에이전트 버전을 `1.1.82`로 올린다. 실제 서버 배포 및 315호 PC 적용(운영자 모드 전환·BASELINE 저장 전 USB 차단 OFF 확인 포함)은 별도 승인 후 진행한다.

---

## 5. 검증 기준

1. **백엔드:** `ExamClassroomServiceTest`, `TeacherPanelControllerTest`, `HeartbeatService` 관련 테스트 및 Flyway 마이그레이션(PostgreSQL/SQLite) 테스트 통과.
2. **에이전트:** `UsbBlockManagerTest`(적용·해제·재적용·연속 ON/OFF 토글 재수렴·스냅샷 유실 복구·10분 워치독·부팅 직후 서버 미응답 워치독), `TeacherPanelEntryTest`(아이콘 경로 및 `.lnk` 스크립트 생성) 통과, `exam-usb-block.ps1` PowerShell 구문 검사 통과.
3. **프론트엔드:** `ExamSettingsPage.test.tsx`, `TeacherPanelPage.test.tsx`, `ClassroomScreenWall.test.tsx`, `RemoteControlDialog.test.tsx` 통과 및 `npm run build` / `tsc` 통과.
4. **실기 미검증 구분:** 개발 PC 단위·통합 테스트 통과 후, 실제 315호 학생 PC USB 꽂기/빼기·휴대폰 MTP 차단·운영자모드/매부팅복구 재부팅 전환 및 교수PC 바탕화면 아이콘 렌더링은 배포 후 실기 확인 항목으로 분리한다.
