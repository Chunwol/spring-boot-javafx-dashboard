# Classroom Exam Controls Design

**Date:** 2026-12-04  
**Project:** `classroom-dashboard`  
**Status:** Design for review  
**Repository:** `D:/git/pelmon-ai-controls-work`

## Goal

Give authorized teachers a web-managed, per-classroom exam policy for AI activity enforcement and optional internet lockdown. The Windows agent must reapply the server's desired policy after reboot, preserve existing firewall configuration while lockdown is active, and restore the settings it changed when a teacher turns lockdown off.

## Agreed requirements

- Existing user decisions: teacher-capable permissions use the current permission system; user/account creation remains in the web administration UI; controls are independently switchable per classroom; domain and local AI process lists must be editable on the web; policy release is web-only; local machine state may be reset at reboot; the agent must fetch and reapply any still-active policy.
- Latest user decision: enable Windows Firewall only while internet lockdown is active; manage pre-existing rules instead of assuming a clean rule set; students must not be able to change the setting.
- Default operational assumption: student sessions use standard Windows accounts. A local administrator can always change host security configuration and is outside the protection guarantee.

## Recommended design

### Web policy and permissions

Keep the existing room-level AI activity switch and add a separate room-level **internet lockdown** switch. Both are stored server-side and returned by agent heartbeat. The existing `AI_POLICY_EDIT` permission gates both controls and policy-list editing; records remain visible only to users with the applicable history-view permission.

Add a central editable policy for blocked AI domains, blocked executable names, and the warning title/body/reason. Seed it from the current agent defaults. Validate and normalize entries server-side; do not accept commands, paths, or firewall rule syntax from the browser. Changes are versioned so the agent can reconcile them safely.

Continue reporting visit events at the domain level, grouped by classroom and PC. Do not claim full HTTPS URLs or search terms: the current agent cannot reliably obtain them without browser integration or TLS interception, which is outside this change.

### Agent enforcement

On startup and every heartbeat, the agent fetches the server's current classroom policy and reconciles its local state. If the classroom policy still enables enforcement after a reboot, the agent reapplies it. Only a teacher-authorized web action changes the server state to released; local warning dismissal or reboot does not release it.

AI-domain enforcement continues through the current hosts-file reconciliation. Local AI process enforcement uses the configured executable-name list. The warning/lock UI uses server-supplied copy and existing web release flow.

### Temporary internet lockdown and firewall state

The internet-lockdown switch changes outbound access only; inbound exposure policy remains as configured, except for the existing agent remote-control path that must remain usable. During activation, the elevated agent:

1. Inspects firewall service/BFE readiness, all active profiles, effective policy source, enabled outbound allow rules, and agent/SCMATE/remote-control executable paths.
2. Saves a per-activation snapshot of only the settings it will change: firewall enabled state for each profile, each profile's outbound default action, and enabled state/source for outbound allow rules that must be suspended. Do not overwrite the original snapshot during policy refreshes in the same activation.
3. Installs narrowly scoped, agent-owned allow rules for the agent (including remote management), SCMATE components, and the minimum network services needed to maintain addressing/name resolution (DHCP/DNS to configured school resolvers). Preserve already-required local teacher remote-control traffic.
4. Enables Windows Firewall on active profiles, switches outbound default to Block, and suspends conflicting existing outbound allow rules that would otherwise defeat the lockdown. Never delete user/GPO rules. If an effective GPO rule cannot be safely suspended, or the allowlist cannot be verified, report enforcement failure/degraded and do not report the room as successfully locked.
5. Confirms policy application and reports the effective state/error to the server.

When the teacher switches lockdown off on the web, the server sends the release policy. The agent removes only its own rules and restores the captured profile values and rule states. Changes made by a higher-priority GPO during the activation must not be overwritten; detect conflicts and report them for administrator resolution. On reboot, the restore point may be lost by the classroom recovery system; the server remains authoritative and the agent captures the restored baseline before applying the still-active policy again.

Existing explicit allow rules can still permit outbound traffic even when the profile default is Block, and an explicit Block can override a matching allow. Therefore the implementation must inventory effective rules and verify the resulting policy; merely enabling Firewall and changing the default action is insufficient. Sources: [Windows Firewall rule precedence](https://learn.microsoft.com/en-us/windows/security/operating-system-security/network-security/windows-firewall/rules), [default outbound action](https://learn.microsoft.com/en-us/powershell/module/netsecurity/set-netfirewallprofile).

### Student tamper resistance

Run enforcement through the privileged agent/service. Keep settings and release controls behind server-side teacher permission checks. Standard student accounts receive no local administrative rights and cannot edit firewall profiles/rules or stop the privileged service. The agent reports service/firewall tampering or policy drift on its next successful heartbeat; do not promise protection against a local administrator.

### Implementation decision (2026-12-04, Claude continuation)

The lockdown does not disable, delete, or rewrite any pre-existing firewall rule. Windows Firewall evaluates block rules before allow rules, so the agent installs its own outbound **Block** rules (group `PCAgent Exam Lockdown`) whose remote addresses are the complement of a small allowlist:

- Pelmon server addresses (resolved by the agent from its configured server URL), SCMATE addresses discovered from current SCMATE client connections, DNS servers, DHCP servers, the PC's own LAN subnets, loopback/link-local/multicast/broadcast, and web-managed extra addresses (IP/CIDR).
- IPv4 blocks the whole complement; IPv6 blocks the global unicast range `2000::/3` except allowed IPv6 addresses.

Because block rules win, every existing allow rule (local, store-app, GPO) stays untouched yet cannot open a hole. Profiles that were disabled are enabled with `DefaultInboundAction Allow` so inbound behaviour (VNC relay, SCMATE, peer update cache) stays as it was while the firewall was off; profiles that were already enabled keep their own inbound settings. Only `PersistentStore` (local) values are changed, so GPO values are never overwritten. Release removes the agent's rules and restores the snapshot of each profile's `Enabled`/`DefaultInboundAction`/`DefaultOutboundAction`.

Verification reads `ActiveStore`: every profile enabled, the agent rules present, and `AllowLocalFirewallRules` not forced off by GPO; otherwise the PC reports FAILED. The agent re-verifies every minute while active and reapplies on drift. Watchdog: if no heartbeat succeeds for 10 minutes while active, the agent restores the snapshot locally and reports `RELEASED_BY_WATCHDOG` once it is back online. Teacher PCs (role TEACHER) never receive the AI or lockdown policy.

## Data and interface changes

- Classroom policy: `aiActivityEnabled`, `internetLockdownEnabled`, policy version, configured domains/process names, warning copy.
- Agent status: desired/applied policy version, applied/degraded/failed state, last apply time, bounded error code/message.
- Audit: who changed policy, classroom, previous/new value, timestamp; no credentials or raw command text.
- Existing domain activity history remains classroom/PC grouped and must not silently expand into full URL/search-query collection.
- Persistence must use the project's supported PostgreSQL and SQLite migration paths where applicable.

## Failure handling

- A firewall service unavailable, profile not writable, unknown SCMATE path, blocked agent endpoint, or non-overridable GPO conflict must be visible in the web status and logs.
- Do not claim lockdown success until the agent verifies the effective outbound policy and its own server reachability.
- A stale local lock is reconciled from server state on first heartbeat. If the server is unreachable at startup, do not invent a local release; retry and preserve the last known enforcement state where it remains present.
- During activation, install and verify management exceptions before applying the outbound block. If the agent loses server communication, a watchdog must restore the prior state after a bounded timeout unless a fresh server heartbeat confirms the desired locked state. The exact timeout is set in implementation and surfaced in the plan.

## Out of scope

- Browser extension installation, full HTTPS URL/search-query collection, TLS interception, custom kernel WFP/NDIS drivers, school gateway/router reconfiguration, and protection against local administrators.
- Disabling all inbound traffic or changing unrelated network profile, proxy, DNS-server, or SCMATE settings.

## Acceptance criteria

- [ ] A teacher with `AI_POLICY_EDIT` can independently toggle AI enforcement and internet lockdown for one classroom; a user without it cannot change either through direct API calls.
- [ ] Authorized users can add/remove validated domains and executable names and edit warning copy; invalid entries are rejected without partial policy updates.
- [ ] AI-domain and local-process policy changes reach an online agent through heartbeat and survive classroom reboot by being reapplied from server state.
- [ ] Domain activity is queryable by classroom, PC, and time range; UI labels it as domain history and does not claim full URLs or search terms.
- [ ] Internet lockdown inventories and verifies effective firewall state, suspends conflicting existing outbound allow rules without deleting them, and permits only the documented agent/remote-control, SCMATE, and required network-service exceptions.
- [ ] Turning lockdown off from the web removes only agent-owned rules and restores the saved firewall profile/rule state without overwriting concurrent GPO changes.
- [ ] A GPO conflict, missing firewall service, failed exception, failed verification, or unavailable SCMATE path is reported as degraded/failed rather than as success.
- [ ] A reboot while policy remains active causes the online agent to reapply it; a reboot does not release a policy held active on the server.
- [ ] Standard student accounts cannot change the managed firewall rules or release the exam lock locally; the web release remains teacher-authorized.

## Main risks

- Effective firewall rules may be controlled by domain/local GPO or third-party security software. The agent must identify unsupported conflicts and avoid destructive rewrites.
- SCMATE and remote-control traffic may involve more executables/services than the currently known client paths; these must be discovered on a target PC before declaring the exception set complete.
- Allowing the agent executable permits all destinations reachable by that executable unless the rule is also destination-scoped. The implementation should restrict it to verified Pelmon endpoints where stable IP/DNS behavior permits, while preserving TLS hostname validation.
- Firewall state verification and restoration need an actual Windows classroom PC. Build/unit checks alone cannot prove the lockdown is safe.

## Review checklist

- Confirm the scope, especially the minimum DNS/DHCP and remote-control exceptions.
- Confirm outbound lockdown is the intended meaning of internet lock; inbound exposure settings remain unchanged except agent remote-control handling.
- Confirm standard student accounts are the assumed tamper-resistance boundary.

## Attempt detection (2026-12-04, after 315 field report)

Browsers do not record failed navigations in history, so a blocked AI site never produced an event. While AI detection is on, hosts entries (domain and www.) point to 127.0.0.77, where the agent reads the TLS SNI or HTTP Host, counts only browser processes, repeats at most once per 60 s per host, posts the event, and locks as soon as the server accepts it. Browser network prediction and the Edge sidebar are disabled during that time to avoid locking on connections the student did not make.

The restore record is stored in `HKLM\SOFTWARE\PCAgent\Exam` (value `FirewallSnapshot`), not in a ProgramData file: standard users cannot write there, so no folder ownership or link handling is needed.
