# Alpha Notification Assistant (Zero GMS, Android 17 AOSP)

Platform-signed privileged `NotificationAssistantService` replacing stock AOSP
`ExtServices` / proprietary Google `Android System Intelligence` (`com.google.android.as`)
so Android 17's native SystemUI notification summaries (`Adjustment.KEY_SUMMARIZATION`)
and notification bundles (`Adjustment.KEY_TYPE`) run natively on Alpha OS with zero GMS
and zero AICore.

## Architecture

1. **SystemUI / Framework Hook (RRO Overlay)**
   - `AlphaNotificationAssistantOverlay` sets:
     - `config_defaultAssistantAccessComponent` = `ai.alphacompute.notificationassistant/ai.alphacompute.notifications.aosp.AlphaNotificationAssistantService`
     - `config_systemNotificationIntelligence` = `ai.alphacompute.notificationassistant`
   - Android 17 (`alpha_stallion_phone`) already ships `systemui/android.app.nm_summarization=true`,
     `notification_classification=true`, and the Settings UI (`NotificationSummarizationActivity`,
     `NotificationBundlesActivity`); this module supplies the missing LLM-backed assistant.
2. **Fail-Closed Privacy Boundary (In-Process)**
   - Before any summarization or Binder IPC, `AlphaNotificationAssistantService.classifySensitivity(...)`
     redacts and skips:
     - 2FA / OTP verification codes
     - Password managers, authenticators, and credential/reset alerts
     - Banking, card, wallet, and financial transaction alerts
     - `VISIBILITY_SECRET` and lockscreen-`VISIBILITY_PRIVATE` notifications while locked or before user unlock
     - Owner-excluded packages
3. **Least-Privilege Permissions & Network Isolation**
   - `AndroidManifest.xml` does **not** request `android.permission.INTERNET`, `INJECT_EVENTS`,
     `READ_SMS`, or `WRITE_SECURE_SETTINGS`.
   - `privapp-permissions-alpha-notification-assistant.xml` whitelists only
     `BIND_NOTIFICATION_ASSISTANT_SERVICE` and `STATUS_BAR_SERVICE`.
   - `sepolicy/alpha_notification_assistant.te` places the service in isolated domain
     `alpha_notification_assistant` with a `neverallow` denying all TCP/UDP/raw/ICMP/packet sockets.
4. **Resident Hybrid Inference Router + Deterministic Fallback**
   - Non-sensitive notifications that warrant summarization (multi-message threads or messages
     >= 48 chars) send a compact Binder IPC call solely to the system-installed, canonical
     release-signed `ai.alphacompute.alphaphone` bridge within a 1.2s latency budget and bounded
     16-task queue.
   - `apps/agent` routes through Alpha's hybrid smart router (`local-llm.ts` / `alpha.llmMode`):
     on-device Gemma 4 E2B when installed and free RAM >= 1024 MB (8 GB Pixel guardrail),
     Eliza Cloud fallback when enabled and reachable, and deterministic grouping fallback otherwise.
   - If the bridge is unbound, low-memory is asserted, or IPC times out, `AlphaNotificationAssistantService`
     attaches a clean bounded single-line deterministic summary (<= 140 chars) with zero blocking.

## Verification

Run the standalone AOSP plan and API-36 compile/policy test:

```bash
python3 apps/app/aosp/notification-assistant/test_nas_plan.py
```

Formal privacy and routing invariants live in `spec/app/notifications/index.md`.
