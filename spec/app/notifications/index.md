# Notification intelligence

How Alpha's native Android 17 `NotificationAssistantService` and resident agent
summarize and bundle incoming notifications without Google Play Services or
AICore. Sensitive notifications (one-time passcodes, credentials, financial
alerts, and lockscreen-private alerts) and owner-excluded packages are redacted
fail-closed before any local or cloud inference runs and are never stored in the
notification digest. Non-sensitive notifications route through Alpha's hybrid
router: on-device Gemma 4 E2B when installed within the 8 GB RAM guardrail,
Eliza Cloud fallback when permitted and reachable, and deterministic offline
grouping otherwise, always emitting a bounded single-line summary.

## Story: Summarize and bundle notifications with fail-closed privacy

> As the owner, I want Android 17 notification summaries and bundles powered by
> Alpha's local-first router without Google services, while guaranteeing that
> 2FA codes, password managers, banking alerts, lockscreen-private alerts, and
> opted-out apps are never summarized, sent to the cloud, or stored.

### The notification state tracks owner policy, hybrid router mode, device RAM/model health, bounded digest count, and the last decision

```quint
type Actor = Owner | System | Router
type Sensitivity = Clear | OtpCode | Credential | Financial | LockscreenPrivate
type BundleType = BundleOther | BundleConversation | BundleSocial | BundleNews | BundlePromo | BundleRecs
type RouterMode = ModeHybrid | ModeLocalOnly | ModeCloud | ModeOffline
type SummarySource = SourceRedacted | SourceLocalLlm | SourceCloudLlm | SourceDeterministic

type RouterHealth = {
  localInstalled: bool,
  freeRamMb: int,
  cloudAvailable: bool,
}

type NotificationPolicy = {
  summarizationEnabled: bool,
  cloudFallbackEnabled: bool,
  optedOutApps: Set[int],
}

type SummaryDecision = {
  notifId: int,
  appId: int,
  sensitivity: Sensitivity,
  bundle: BundleType,
  source: SummarySource,
  summaryLen: int,
  sentToCloud: bool,
  storedInDigest: bool,
}

type NotifEffect =
  | CallLocalLlm({ notifId: int, appId: int })
  | CallCloudLlm({ notifId: int, appId: int })
  | AttachAdjustment({ notifId: int, bundle: BundleType, source: SummarySource, summaryLen: int })
  | RecordDigest({ notifId: int, appId: int, bundle: BundleType, summaryLen: int })

type NotificationState = {
  policy: NotificationPolicy,
  mode: RouterMode,
  health: RouterHealth,
  lastNotifId: int,
  storedCount: int,
  lastDecision: SummaryDecision,
}

type NotificationMoved = { state: NotificationState, out: List[NotifEffect] }

pure val maxSummaryChars = 140
pure val minLocalRamMb = 1024
pure val maxStoredDigest = 50

pure val initial: NotificationState = {
  policy: {
    summarizationEnabled: true,
    cloudFallbackEnabled: true,
    optedOutApps: Set(),
  },
  mode: ModeHybrid,
  health: {
    localInstalled: false,
    freeRamMb: 0,
    cloudAvailable: false,
  },
  lastNotifId: 0,
  storedCount: 0,
  lastDecision: {
    notifId: 0,
    appId: 0,
    sensitivity: Clear,
    bundle: BundleOther,
    source: SourceRedacted,
    summaryLen: 0,
    sentToCloud: false,
    storedInDigest: false,
  },
}

pure def isSensitive(s: Sensitivity): bool = s != Clear

pure def localLlmReady(health: RouterHealth): bool =
  health.localInstalled and health.freeRamMb >= minLocalRamMb

pure def clampSummaryLen(rawLen: int): int =
  if (rawLen <= 0) 0 else if (rawLen > maxSummaryChars) maxSummaryChars else rawLen

pure def selectSummarySource(
  policy: NotificationPolicy,
  mode: RouterMode,
  health: RouterHealth,
  appId: int,
  sensitivity: Sensitivity,
): SummarySource =
  if (isSensitive(sensitivity) or not(policy.summarizationEnabled) or policy.optedOutApps.contains(appId)) {
    SourceRedacted
  } else if (mode == ModeOffline) {
    SourceDeterministic
  } else if (mode == ModeLocalOnly) {
    if (localLlmReady(health)) SourceLocalLlm else SourceDeterministic
  } else if (mode == ModeCloud) {
    if (policy.cloudFallbackEnabled and health.cloudAvailable) SourceCloudLlm
    else if (localLlmReady(health)) SourceLocalLlm
    else SourceDeterministic
  } else {
    if (localLlmReady(health)) SourceLocalLlm
    else if (policy.cloudFallbackEnabled and health.cloudAvailable) SourceCloudLlm
    else SourceDeterministic
  }

pure val activeValues = Set(true, false)
pure val allowedValues = Set(true, false)
pure val modeValues = Set(ModeHybrid, ModeLocalOnly, ModeCloud, ModeOffline)
pure val appIdValues = Set(1, 2)
pure val localInstalledValues = Set(true, false)
pure val freeRamMbValues = Set(512, 1400)
pure val cloudAvailableValues = Set(true, false)
pure val notifIdValues = Set(1, 2, 3)
pure val sensitivityValues = Set(Clear, OtpCode, Credential, Financial, LockscreenPrivate)
pure val bundleValues = Set(BundleOther, BundleConversation, BundleSocial, BundleNews, BundlePromo, BundleRecs)
pure val rawSummaryLenValues = Set(0, 64, 220)
pure val rawLenValues = Set(-5, 0, 64, 140, 220)
pure val policyValues = Set(
  { summarizationEnabled: true, cloudFallbackEnabled: true, optedOutApps: Set() },
  { summarizationEnabled: true, cloudFallbackEnabled: false, optedOutApps: Set(1) },
  { summarizationEnabled: false, cloudFallbackEnabled: true, optedOutApps: Set() },
)
pure val healthValues = Set(
  { localInstalled: false, freeRamMb: 512, cloudAvailable: false },
  { localInstalled: true, freeRamMb: 512, cloudAvailable: true },
  { localInstalled: true, freeRamMb: 1400, cloudAvailable: false },
  { localInstalled: true, freeRamMb: 1400, cloudAvailable: true },
)
pure val weight_setSummarizationEnabled = 8
pure val weight_setCloudFallback = 8
pure val weight_setRouterMode = 10
pure val weight_optOutApp = 10
pure val weight_optInApp = 8
pure val weight_updateHealth = 15
pure val weight_processNotification = 30
```

### The owner configures summarization, cloud fallback, router mode, and per-package opt-outs

```quint
pure def canSetSummarizationEnabled(n: NotificationState, active: bool, by: Actor): bool =
  by == Owner and active != n.policy.summarizationEnabled

pure def setSummarizationEnabled(n: NotificationState, active: bool, by: Actor): NotificationMoved =
  {
    state: { ...n, policy: { ...n.policy, summarizationEnabled: active } },
    out: List(),
  }

pure def canSetCloudFallback(n: NotificationState, allowed: bool, by: Actor): bool =
  by == Owner and allowed != n.policy.cloudFallbackEnabled

pure def setCloudFallback(n: NotificationState, allowed: bool, by: Actor): NotificationMoved =
  {
    state: { ...n, policy: { ...n.policy, cloudFallbackEnabled: allowed } },
    out: List(),
  }

pure def canSetRouterMode(n: NotificationState, mode: RouterMode, by: Actor): bool =
  by == Owner and mode != n.mode

pure def setRouterMode(n: NotificationState, mode: RouterMode, by: Actor): NotificationMoved =
  {
    state: { ...n, mode: mode },
    out: List(),
  }

pure def canOptOutApp(n: NotificationState, appId: int, by: Actor): bool =
  by == Owner and appId > 0 and not(n.policy.optedOutApps.contains(appId))

pure def optOutApp(n: NotificationState, appId: int, by: Actor): NotificationMoved =
  {
    state: { ...n, policy: { ...n.policy, optedOutApps: n.policy.optedOutApps.union(Set(appId)) } },
    out: List(),
  }

pure def canOptInApp(n: NotificationState, appId: int, by: Actor): bool =
  by == Owner and n.policy.optedOutApps.contains(appId)

pure def optInApp(n: NotificationState, appId: int, by: Actor): NotificationMoved =
  {
    state: { ...n, policy: { ...n.policy, optedOutApps: n.policy.optedOutApps.exclude(Set(appId)) } },
    out: List(),
  }
```

### The resident router reports local model availability, available device RAM, and cloud reachability

```quint
pure def canUpdateHealth(
  n: NotificationState,
  localInstalled: bool,
  freeRamMb: int,
  cloudAvailable: bool,
  by: Actor,
): bool =
  by == Router and freeRamMb >= 0 and (
    localInstalled != n.health.localInstalled
      or freeRamMb != n.health.freeRamMb
      or cloudAvailable != n.health.cloudAvailable
  )

pure def updateHealth(
  n: NotificationState,
  localInstalled: bool,
  freeRamMb: int,
  cloudAvailable: bool,
  by: Actor,
): NotificationMoved =
  {
    state: {
      ...n,
      health: {
        localInstalled: localInstalled,
        freeRamMb: freeRamMb,
        cloudAvailable: cloudAvailable,
      },
    },
    out: List(),
  }
```

### Each enqueued notification passes fail-closed privacy and opt-out checks before routing to local Gemma, cloud fallback, or deterministic offline grouping

```quint
pure def canProcessNotification(
  n: NotificationState,
  notifId: int,
  appId: int,
  sensitivity: Sensitivity,
  bundle: BundleType,
  rawSummaryLen: int,
  by: Actor,
): bool =
  by == System and notifId > n.lastNotifId and appId > 0 and rawSummaryLen >= 0

pure def processNotification(
  n: NotificationState,
  notifId: int,
  appId: int,
  sensitivity: Sensitivity,
  bundle: BundleType,
  rawSummaryLen: int,
  by: Actor,
): NotificationMoved =
  val chosen = selectSummarySource(n.policy, n.mode, n.health, appId, sensitivity)
  val bounded = clampSummaryLen(rawSummaryLen)
  val usesCloud = chosen == SourceCloudLlm
  val usesLocal = chosen == SourceLocalLlm
  val nextStored = if (n.storedCount < maxStoredDigest) n.storedCount + 1 else maxStoredDigest
  val effects =
    if (usesLocal) List(
      CallLocalLlm({ notifId: notifId, appId: appId }),
      AttachAdjustment({ notifId: notifId, bundle: bundle, source: chosen, summaryLen: bounded }),
      RecordDigest({ notifId: notifId, appId: appId, bundle: bundle, summaryLen: bounded }),
    )
    else if (usesCloud) List(
      CallCloudLlm({ notifId: notifId, appId: appId }),
      AttachAdjustment({ notifId: notifId, bundle: bundle, source: chosen, summaryLen: bounded }),
      RecordDigest({ notifId: notifId, appId: appId, bundle: bundle, summaryLen: bounded }),
    )
    else List(
      AttachAdjustment({ notifId: notifId, bundle: bundle, source: chosen, summaryLen: bounded }),
      RecordDigest({ notifId: notifId, appId: appId, bundle: bundle, summaryLen: bounded }),
    )
  if (chosen == SourceRedacted) {
    state: {
      ...n,
      lastNotifId: notifId,
      lastDecision: {
        notifId: notifId,
        appId: appId,
        sensitivity: sensitivity,
        bundle: BundleOther,
        source: SourceRedacted,
        summaryLen: 0,
        sentToCloud: false,
        storedInDigest: false,
      },
    },
    out: List(),
  } else {
    state: {
      ...n,
      lastNotifId: notifId,
      storedCount: nextStored,
      lastDecision: {
        notifId: notifId,
        appId: appId,
        sensitivity: sensitivity,
        bundle: bundle,
        source: chosen,
        summaryLen: bounded,
        sentToCloud: usesCloud,
        storedInDigest: true,
      },
    },
    out: effects,
  }
```

## Story: Enforce fail-closed privacy, RAM guardrails, and bounded summaries

> As the owner, I want machine-checked proofs that sensitive notifications never
> reach cloud inference or digest storage, opted-out apps are never processed,
> local inference respects the 8 GB device RAM guardrail, and every summary stays
> within a concise single-line bound.

### Sensitive notifications are always redacted and never sent to cloud or stored in the digest

```quint
pure def alwaysSensitiveNeverExfiltratedOrStored(n: NotificationState): bool =
  isSensitive(n.lastDecision.sensitivity) implies (
    n.lastDecision.source == SourceRedacted
      and not(n.lastDecision.sentToCloud)
      and not(n.lastDecision.storedInDigest)
      and n.lastDecision.summaryLen == 0
  )
```

### Summary length, stored digest count, RAM metrics, and notification ids stay bounded and non-negative

```quint
pure def alwaysSummaryAndDigestBounded(n: NotificationState): bool =
  n.lastNotifId >= 0
    and n.health.freeRamMb >= 0
    and n.storedCount >= 0
    and n.storedCount <= maxStoredDigest
    and n.lastDecision.summaryLen >= 0
    and n.lastDecision.summaryLen <= maxSummaryChars
    and (n.lastDecision.source == SourceRedacted implies (
      not(n.lastDecision.sentToCloud) and not(n.lastDecision.storedInDigest) and n.lastDecision.summaryLen == 0
    ))
```

### Every emitted inference, adjustment, and storage effect obeys privacy, opt-out, RAM, and mode rules

```quint
pure def stepPrivacyAndRoutingEnforced(
  before: NotificationState,
  via: str,
  after: NotificationState,
  out: List[NotifEffect],
): bool =
  (via == "processNotification" and (
    isSensitive(after.lastDecision.sensitivity)
      or not(before.policy.summarizationEnabled)
      or before.policy.optedOutApps.contains(after.lastDecision.appId)
  ) implies (
    out.length() == 0
      and after.storedCount == before.storedCount
      and after.lastDecision.source == SourceRedacted
      and not(after.lastDecision.sentToCloud)
      and not(after.lastDecision.storedInDigest)
  ))
    and out.every(e => match e {
      | CallLocalLlm(c) =>
        via == "processNotification"
          and before.policy.summarizationEnabled
          and before.mode != ModeOffline
          and localLlmReady(before.health)
          and not(before.policy.optedOutApps.contains(c.appId))
          and not(isSensitive(after.lastDecision.sensitivity))
      | CallCloudLlm(c) =>
        via == "processNotification"
          and before.policy.summarizationEnabled
          and before.policy.cloudFallbackEnabled
          and before.health.cloudAvailable
          and before.mode != ModeLocalOnly
          and before.mode != ModeOffline
          and not(before.policy.optedOutApps.contains(c.appId))
          and not(isSensitive(after.lastDecision.sensitivity))
      | AttachAdjustment(a) =>
        via == "processNotification"
          and before.policy.summarizationEnabled
          and a.source != SourceRedacted
          and a.summaryLen >= 0
          and a.summaryLen <= maxSummaryChars
          and not(isSensitive(after.lastDecision.sensitivity))
      | RecordDigest(r) =>
        via == "processNotification"
          and before.policy.summarizationEnabled
          and not(before.policy.optedOutApps.contains(r.appId))
          and r.summaryLen >= 0
          and r.summaryLen <= maxSummaryChars
          and not(isSensitive(after.lastDecision.sensitivity))
    })
```

### Routing laws hold for all policy, RAM, mode, and sensitivity inputs

```quint
pure def lawSensitiveAlwaysRedacted(
  policy: NotificationPolicy,
  mode: RouterMode,
  health: RouterHealth,
  appId: int,
  sensitivity: Sensitivity,
): bool =
  isSensitive(sensitivity) implies selectSummarySource(policy, mode, health, appId, sensitivity) == SourceRedacted

pure def lawOptedOutNeverSummarized(
  policy: NotificationPolicy,
  mode: RouterMode,
  health: RouterHealth,
  appId: int,
  sensitivity: Sensitivity,
): bool =
  policy.optedOutApps.contains(appId) implies selectSummarySource(policy, mode, health, appId, sensitivity) == SourceRedacted

pure def lawLowRamNeverRunsLocalLlm(
  policy: NotificationPolicy,
  mode: RouterMode,
  health: RouterHealth,
  appId: int,
  sensitivity: Sensitivity,
): bool =
  (not(health.localInstalled) or health.freeRamMb < minLocalRamMb)
    implies selectSummarySource(policy, mode, health, appId, sensitivity) != SourceLocalLlm

pure def lawLocalOnlyNeverUsesCloud(
  policy: NotificationPolicy,
  health: RouterHealth,
  appId: int,
  sensitivity: Sensitivity,
): bool =
  selectSummarySource(policy, ModeLocalOnly, health, appId, sensitivity) != SourceCloudLlm

pure def lawOfflineNeverUsesLlm(
  policy: NotificationPolicy,
  health: RouterHealth,
  appId: int,
  sensitivity: Sensitivity,
): bool =
  val chosen = selectSummarySource(policy, ModeOffline, health, appId, sensitivity)
  chosen == SourceRedacted or chosen == SourceDeterministic

pure def lawClampedSummaryBounded(rawLen: int): bool =
  val bounded = clampSummaryLen(rawLen)
  bounded >= 0 and bounded <= maxSummaryChars
```

### The model reaches local Gemma summarization, cloud fallback, deterministic offline fallback, sensitive redaction, and per-app opt-out

```quint
pure def sometimesLocalSummary(n: NotificationState): bool =
  n.lastDecision.source == SourceLocalLlm and n.lastDecision.storedInDigest

pure def sometimesCloudFallbackSummary(n: NotificationState): bool =
  n.lastDecision.source == SourceCloudLlm and n.lastDecision.sentToCloud

pure def sometimesDeterministicFallback(n: NotificationState): bool =
  n.lastDecision.source == SourceDeterministic and not(n.lastDecision.sentToCloud)

pure def sometimesSensitiveRedacted(n: NotificationState): bool =
  n.lastDecision.notifId > 0 and isSensitive(n.lastDecision.sensitivity) and n.lastDecision.source == SourceRedacted

pure def sometimesOptedOutSkipped(n: NotificationState): bool =
  n.lastDecision.notifId > 0 and n.policy.optedOutApps.contains(n.lastDecision.appId) and n.lastDecision.source == SourceRedacted

pure val eval_witness_sometimesLocalSummary = (
  ("updateHealth", true, 1400, false, Router),
  ("processNotification", 1, 1, Clear, BundleConversation, 64, System),
)

pure val eval_witness_sometimesCloudFallbackSummary = (
  ("updateHealth", false, 512, true, Router),
  ("processNotification", 1, 1, Clear, BundleNews, 220, System),
)

pure val eval_witness_sometimesDeterministicFallback =
  ("processNotification", 1, 1, Clear, BundlePromo, 64, System)

pure val eval_witness_sometimesSensitiveRedacted = (
  ("updateHealth", true, 1400, true, Router),
  ("processNotification", 1, 1, OtpCode, BundleConversation, 64, System),
)

pure val eval_witness_sometimesOptedOutSkipped = (
  ("optOutApp", 1, Owner),
  ("updateHealth", true, 1400, true, Router),
  ("processNotification", 1, 1, Clear, BundleSocial, 64, System),
)

pure val eval_witness_canOptInApp = (
  ("optOutApp", 1, Owner),
  ("optInApp", 1, Owner),
)

pure val eval_witness_canSetSummarizationEnabled =
  ("setSummarizationEnabled", false, Owner)

pure val eval_witness_canSetCloudFallback =
  ("setCloudFallback", false, Owner)

pure val eval_witness_canSetRouterMode =
  ("setRouterMode", ModeLocalOnly, Owner)
```
