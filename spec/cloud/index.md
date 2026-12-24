# Cloud

Alpha's cloud is eliza's: `@elizaos/cloud` at the pin, which specifies its
own profile, routes, sign-in, device keys, entitlement, plans and billing
(`.eliza/spec/cloud/`). What Alpha owns, and this spec states, is which
deployment the app talks to in each environment, how Alpha's app is
registered with it as a native client, what its asset links must say,
which of its routes Alpha's screens reach through the phone, how an
operator brings a deployment up, including Alpha's own on Cloudflare, and
the gates a local cloud must pass.
The profiles, the seed and the commands that check them are `apps/cloud`.

- [Local cloud](./local.md): eliza's own server on this computer, and the gates Alpha's contract passes on it
- [Provisioning](./provisioning.md): the operator's commands, in order, each read back before the next
- [Rollout](./rollout.md): Alpha's own cloud on Cloudflare, the serve step

## Story: Know which cloud the app talks to

> As the owner, I want my phone to talk to one cloud, named once, so that
> my sign-in, my plan and my mail never go to a host the product did not
> choose.

### A hosted environment's profile answers at its deployment's cloud and keeps its returns on its deployment's App Link host

`@repo/deployment` names the cloud and the App Link host of each
hosted environment. Alpha's hosted profile uses the same API origin and web
host, where Alpha's registration sends its sign-in and billing returns. The local environment runs
the staging profile on this computer, where the cloud's origin is known only
once it listens.

```quint
type Hosts = { cloud: str, appLinkHost: str }
type ProfileHosts = { api: str, webHost: str }

pure def profileFits(deployment: Hosts, profile: ProfileHosts): bool =
  profile.api == deployment.cloud and profile.webHost == deployment.appLinkHost
```

### Hosted production and staging share no API or App Link hostname

Production and staging each use their own API and App Link hostnames.
An API hostname in either environment also differs from the other
environment's App Link hostname.

```quint
type HostNames = { apiHost: str, appLinkHost: str }

pure def hostedSeparate(production: HostNames, staging: HostNames): bool =
  Set(production.apiHost).union(Set(production.appLinkHost)).intersect(Set(staging.apiHost).union(Set(staging.appLinkHost))).size() == 0
```

## Story: Register Alpha's app with the cloud

> As the owner, I want the cloud to send my sign-in back only to Alpha's
> own app, signed by Alpha's own key, so that no other app can take my
> account's key.

What a registration holds and how the cloud admits a client is eliza's
(`spec/cloud/nativeClients/registry.md`, "Story: Admit only a registered
native client"); applying it is eliza's `client apply`
(`spec/cloud/nativeClients/registry.md`, "Story: Apply my app's
registration from its reviewed file").

### Alpha registers one client in each environment, under its own package and name

```quint
type Environment = Production | Staging
type ReturnUrl = { origin: str, path: str }
type Registration = {
  clientId: str, environment: Environment, displayName: str, androidPackage: str,
  certFingerprints: List[str], signInReturn: ReturnUrl, billingReturn: ReturnUrl, connectReturn: ReturnUrl
}

pure val alphaPackage = "ai.alphacompute.alphaphone"
pure val alphaName = "Alpha"
```

### Production trusts only the release signer, and staging also the debug signer

The release signer is the public digest of the key Alpha's distributed
builds are signed with (`apps/app/aosp/signing/release-signer.json`). The debug
signer is the digest of the Android host's debug keystore; it is added here
when the Android area brings that keystore in, and until then staging trusts
the release signer alone.

```quint
pure val releaseSigner = "ED:BF:CA:CB:1D:A6:89:00:8B:F4:E7:D6:75:17:6C:30:2D:EC:F8:31:61:A8:77:EB:8B:1D:E4:FF:AE:04:45:ED"
pure val debugSigners: List[str] = List()

pure def signersOf(environment: Environment): List[str] =
  if (environment == Staging) List(releaseSigner).concat(debugSigners) else List(releaseSigner)
```

### The release signer is never a debug signer

A debug keystore is in the repository; a release signed by it could be
installed over a phone by anyone who holds the repository.

```quint
pure def lawTheReleaseSignerIsNoDebugSigner(environment: Environment): bool =
  not(debugSigners.includes(releaseSigner)) and signersOf(environment).nthOr(0, "") == releaseSigner
```

### Each return is on the environment's web origin, at the paths Alpha's App Links open, and a Google connection returns to Alpha's own connect return

The sign-in and billing returns are the paths phones installed before this
rebuild already open (`/alphaphone/auth/callback`,
`/alphaphone/billing/return`). A Google connection finished for Alpha
redirects to `/alphaphone/connect/return`, which Alpha's App Link opens in
Alpha, so the owner is brought back rather than left on a page that only
says the connection is finished (`spec/cloud/returnPages.md`, "A Google
connection finished for an enabled registration without a connect return
shows ReturnToApp as connected, with no action"). Where the App Link did not
open Alpha, the cloud shows its page for that return, whose one action
opens Alpha.

```quint
pure val connectReturnPath = "/alphaphone/connect/return"

pure def registrationOf(environment: Environment, web: str): Registration = {
  clientId: alphaPackage, environment: environment, displayName: alphaName, androidPackage: alphaPackage,
  certFingerprints: signersOf(environment),
  signInReturn: { origin: web, path: "/alphaphone/auth/callback" },
  billingReturn: { origin: web, path: "/alphaphone/billing/return" },
  connectReturn: { origin: web, path: connectReturnPath }
}
```

### No return lies on the API origin, which serves no page

eliza's registry refuses one (`spec/cloud/nativeClients/registry.md`, "A
registration is accepted only when the registry stays valid and no return
lies on the API origin, and it never changes how another client is
admitted"), so a registration whose web origin is its cloud's API origin
could never be applied.

```quint
pure def returnsOffApi(registration: Registration, api: str): bool =
  registration.signInReturn.origin != api and registration.billingReturn.origin != api
    and registration.connectReturn.origin != api
```

### An environment's asset links hold exactly one statement for Alpha's package, naming that environment's signers

```quint
type Statement = { packageName: str, fingerprints: List[str] }

pure def assetLinksNameAlpha(statements: List[Statement], environment: Environment): bool =
  statements.select(s => s.packageName == alphaPackage) == List({ packageName: alphaPackage, fingerprints: signersOf(environment) })
```

## Story: Operate Alpha's own cloud

> As the owner, I want my phone to use Alpha Cloud at the hosts Alpha
> names, with Alpha's model, sign-in and services.

Alpha deploys eliza's cloud on Cloudflare ([Rollout](./rollout.md)) at the
hosted origins in `@repo/deployment`. The operator completes the profile
from `apps/cloud/profile/candidate.example.json` for those environments.

### Alpha's own cloud offers inference, speech, maps, managed Google and billing, under Alpha's name, its entitlements for Alpha's package

The hosted speech profile gives the relay a secure WebSocket origin. The
relay appends the provider's transcription and synthesis paths to that
origin. The profile therefore supplies no endpoint path.

```quint
pure val ownCloudName = "Alpha Cloud"
pure val ownCapabilities: List[str] = List("inference", "speech", "maps", "managedGoogle", "billing")

pure def offersAlphasServices(name: str, audience: str, capabilities: List[str]): bool =
  name == ownCloudName and audience == alphaPackage and capabilities == ownCapabilities
```

### Alpha's own cloud uses Cloudflare to mail sign-in codes from its own address

The reviewed profile names `SIGN_IN_EMAIL` in both environments. The API
Worker binds Cloudflare Email Sending to that name and allows it to send
from `noreply@auth.alphaphone.dev` only.

```quint
pure val ownMailSender = "noreply@auth.alphaphone.dev"
pure val ownMailBinding = "SIGN_IN_EMAIL"

pure def mailsAsAlpha(sender: str, binding: str): bool =
  sender == ownMailSender and binding == ownMailBinding
```

### Chat on Alpha's own cloud is Alpha's model, and a request that names no cap is quoted and sent at the longest reply its provider generates

Alpha's cloud sends chat requests directly to Cerebras in both hosted
environments. Clef uses its own decision endpoint. Eliza's cloud quotes a
call at its model's default cap and refuses one for a model that has none.
It forwards only the caller's own cap. Alpha's phone
names none, so the model's default is the longest reply its provider
generates, never a shorter one.

```quint
pure val alphaModel = "qwen-3.8-27b"
pure val alphaModelLongestReply = 40960

pure def chatModelFits(endpoint: str, model: str, upstream: str, defaultCap: int): bool =
  endpoint == "https://api.cerebras.ai/v1" and model == alphaModel and
  upstream == alphaModel and defaultCap == alphaModelLongestReply
```

## Story: Reach my account's services from the app

> As the owner, I want every screen that reads my account, plan, billing,
> referrals, maps, Google connection, mail, calendar and Drive to reach the cloud
> through my phone, so that none of them is refused because the phone
> could not load Alpha's list of cloud routes.

The app hands eliza's `ElizaCloud` plugin one route table, which eliza loads
only whole: one route that is not a device route a page may use refuses
every route (`spec/os/signIn/cloudRequests.md`, "A cloud table is loaded
only when every route is a device route the page may use"). The service
document and a device's own sign-out belong to sign-in and go through
eliza's sign-in plugin.

### Each route of Alpha's cloud table is one of eliza's device routes by method and path, buffered, outside sign-in, and needs no stepped-up session

The phone attaches the credential for each route. The page never holds
it (`spec/os/signIn/cloudRequests.md`). Google status, accounts, browser
consent initiation and the Gmail, calendar and Drive reads use the device
lease (`Mail`). Disconnect and native Google connection accept a device
key or an account session (`KeyOrSession`). The phone sends the device
key on disconnect. Managed Gmail operations use the account session
(`Session`) the phone holds after the owner signs in again.
A missing mail lease prompts
another sign-in for mail without ending the current account session. The
phone distinguishes that refusal from a missing session and from a billing
request that needs reauthentication (`spec/app/platform/index.md`).
The billing portal and every change to a running plan need a recent sign-in
(`FreshSession`). The phone sends them with that account session, and
the cloud refuses one that is too old. Alpha never asks for a stepped-up
session, so a route that needs one, or the sign-in's own session family
(`NeverAsked`), could never be sent. Sign-in owns the routes under `/api/v1/auth/`,
`/api/v1/app-auth/`, `/api/v1/api-keys/`, `/api/public/` and
`/api/v1/voice/speech/`.

```quint
type Verb = Get | Post | Patch | Delete
type Auth = Public | KeyOrSession | Mail | Session | FreshSession | NeverAsked
type Listing = { matches: int, buffered: bool, auth: Auth }

pure val signInPrefixes: List[str] = List("/api/v1/auth/", "/api/v1/app-auth/", "/api/v1/api-keys/", "/api/public/", "/api/v1/voice/speech/")

pure def pageRoute(listing: Listing, underSignIn: bool): bool =
  listing.matches == 1 and listing.buffered and not(underSignIn) and listing.auth != NeverAsked
```

### The table lists every route Alpha's screens and eliza's managed mail client send, each with the query keys they send

Path parameters are written `{name}`. The Gmail and inbox routes, with
their keys, are the ones eliza's managed Gmail client
(`@elizaos/plugin-inbox`) builds. The Drive browser sends the owner side,
the selected grant and the expected Google account on each read.
Settings manages connections. Only the native Files broker can submit
reviewed folder creation and metadata changes with the owner's session
and a write grant. The shared web table includes only reads for Drive.

```quint
type TableRoute = { verb: Verb, path: str, query: List[str] }

pure val cloudTable: List[TableRoute] = List(
  { verb: Get, path: "/api/v1/user", query: List() },
  { verb: Get, path: "/api/v1/referrals", query: List() },
  { verb: Post, path: "/api/v1/referrals/apply", query: List() },
  { verb: Get, path: "/api/v1/subscriptions/plans", query: List() },
  { verb: Post, path: "/api/v1/subscriptions/checkout", query: List() },
  { verb: Post, path: "/api/v1/subscriptions/checkout/confirm", query: List() },
  { verb: Post, path: "/api/v1/subscriptions/portal", query: List() },
  { verb: Post, path: "/api/v1/subscriptions/cancel", query: List() },
  { verb: Post, path: "/api/v1/subscriptions/cancel/undo", query: List() },
  { verb: Get, path: "/api/v1/subscriptions/cancel/undo/review", query: List() },
  { verb: Post, path: "/api/v1/subscriptions/upgrade/review", query: List() },
  { verb: Post, path: "/api/v1/subscriptions/upgrade/confirm", query: List() },
  { verb: Post, path: "/api/v1/subscriptions/upgrade/{commandId}/payment", query: List() },
  { verb: Post, path: "/api/v1/subscriptions/downgrade/review", query: List() },
  { verb: Post, path: "/api/v1/subscriptions/downgrade/confirm", query: List() },
  { verb: Get, path: "/api/v1/subscriptions/commands", query: List("limit", "cursor") },
  { verb: Post, path: "/api/v1/subscription/redeem", query: List() },
  { verb: Get, path: "/api/v1/subscription/entitlement", query: List() },
  { verb: Get, path: "/api/v1/subscription/entitlement-keys", query: List() },
  { verb: Get, path: "/api/v1/billing/limits", query: List() },
  { verb: Get, path: "/api/v1/billing/invoices", query: List() },
  { verb: Get, path: "/api/v1/billing/invoices/{invoiceId}", query: List() },
  { verb: Get, path: "/api/v1/maps/capabilities", query: List() },
  { verb: Post, path: "/api/v1/maps/geocode", query: List() },
  { verb: Post, path: "/api/v1/maps/places/search", query: List() },
  { verb: Post, path: "/api/v1/maps/places/details", query: List() },
  { verb: Post, path: "/api/v1/maps/routes", query: List() },
  { verb: Post, path: "/api/v1/maps/tiles/viewport", query: List() },
  { verb: Get, path: "/api/v1/maps/tiles/{z}/{x}/{y}", query: List() },
  { verb: Get, path: "/api/v1/eliza/google/status", query: List("side", "grantId") },
  { verb: Get, path: "/api/v1/eliza/google/accounts", query: List("side") },
  { verb: Post, path: "/api/v1/eliza/google/connect/initiate", query: List() },
  { verb: Post, path: "/api/v1/eliza/google/disconnect", query: List() },
  { verb: Get, path: "/api/v1/eliza/google/drive/about", query: List("side", "grantId", "expectedAccountId") },
  { verb: Get, path: "/api/v1/eliza/google/drive/drives", query: List("side", "grantId", "expectedAccountId", "pageSize", "pageToken") },
  { verb: Get, path: "/api/v1/eliza/google/drive/files", query: List("side", "grantId", "expectedAccountId", "pageSize", "pageToken", "parentId", "corpora", "driveId", "orderBy", "trashed", "excludeFolders", "starred", "sharedWithMe", "fullTextContains", "mimeType", "ownerEmail", "modifiedAfter", "modifiedBefore") },
  { verb: Get, path: "/api/v1/eliza/google/drive/files/{fileId}", query: List("side", "grantId", "expectedAccountId") },
  { verb: Get, path: "/api/v1/eliza/google/drive/files/{fileId}/content", query: List("side", "grantId", "expectedAccountId", "previewKind") },
  { verb: Get, path: "/api/v1/eliza/google/drive/files/{fileId}/export", query: List("side", "grantId", "expectedAccountId", "mimeType", "sourceMimeType") },
  { verb: Get, path: "/api/v1/eliza/google/gmail/search", query: List("side", "grantId", "query", "maxResults", "pageToken") },
  { verb: Get, path: "/api/v1/eliza/google/gmail/read", query: List("side", "grantId", "messageId") },
  { verb: Get, path: "/api/v1/eliza/google/gmail/inbox-v1/capabilities", query: List("grantId") },
  { verb: Get, path: "/api/v1/eliza/google/gmail/inbox-v1/thread", query: List("grantId", "threadId", "offset", "historyId") },
  { verb: Get, path: "/api/v1/eliza/google/gmail/inbox-v1/attachment", query: List("grantId", "messageId", "partId", "historyId") },
  { verb: Get, path: "/api/v1/eliza/google/gmail/inbox-v1/drafts", query: List("grantId", "pageToken") },
  { verb: Get, path: "/api/v1/eliza/google/gmail/inbox-v1/draft", query: List("grantId", "draftId") },
  { verb: Post, path: "/api/v1/eliza/google/gmail/inbox-v1/operations", query: List() },
  { verb: Post, path: "/api/v1/eliza/google/gmail/inbox-v1/operations/{requestId}/dispatch", query: List() },
  { verb: Get, path: "/api/v1/eliza/google/gmail/inbox-v1/operations/{requestId}", query: List("grantId") },
  { verb: Get, path: "/api/v1/eliza/google/calendar/calendars", query: List("grantId", "side") },
  { verb: Get, path: "/api/v1/eliza/google/calendar/feed", query: List("grantId", "side", "calendarId", "timeMin", "timeMax", "timeZone") },
  { verb: Get, path: "/api/v1/eliza/google/calendar/events/{eventId}", query: List("grantId", "calendarId") }
)

pure val nativeDriveEdits: List[TableRoute] = List(
  { verb: Post, path: "/api/v1/eliza/google/drive/files", query: List() },
  { verb: Patch, path: "/api/v1/eliza/google/drive/files/{fileId}", query: List() }
)
```

## Story: Come back to Alpha after authorizing a connection in my browser

> As the owner returning from a provider's consent page, I want one plain
> way back into Alpha that carries only what Alpha needs, and a clear
> message when the return cannot be used.

The provider sends the browser to Alpha's return page
(`apps/app/public/delegation-return.html`), which hands the result to the
app through Alpha's own link, `alphaphone://cloud-delegation`. The app,
not the page, checks that the state is the one it is waiting for.

### The return page clears the query from its address, and hands back only a well-formed return with exactly one result

A return has exactly one state of 43 URL-safe characters, a code of at most
4096 characters or an error but never both, a description of at most 2000
characters only beside an error, no key twice and no other key. A cancelled
authorization hands back the error alone; a reopened page with an empty
query asks to go back to Alpha.

```quint
type ReturnQuery = {
  given: int, repeated: bool, unknown: bool, stateValid: bool,
  hasCode: bool, codeFits: bool, hasError: bool, hasDescription: bool, descriptionFits: bool
}
type ReturnAnswer = Reopened | InvalidReturn | Cancelled | Continue

pure def returnAnswer(q: ReturnQuery): ReturnAnswer =
  if (q.given == 0) Reopened
  else if (q.repeated or q.unknown or not(q.stateValid) or q.hasCode == q.hasError
    or (q.hasCode and not(q.codeFits))
    or (q.hasDescription and (not(q.hasError) or not(q.descriptionFits)))) InvalidReturn
  else if (q.hasError) Cancelled
  else Continue

pure def lawHandsBackOneResult(q: ReturnQuery): bool =
  (returnAnswer(q) == Continue or returnAnswer(q) == Cancelled)
    implies (q.stateValid and not(q.repeated) and not(q.unknown) and q.hasCode != q.hasError)

pure val qValues: Set[ReturnQuery] = Set(
  { given: 0, repeated: false, unknown: false, stateValid: false, hasCode: false, codeFits: true, hasError: false, hasDescription: false, descriptionFits: true },
  { given: 2, repeated: false, unknown: false, stateValid: true, hasCode: true, codeFits: true, hasError: false, hasDescription: false, descriptionFits: true },
  { given: 2, repeated: false, unknown: false, stateValid: true, hasCode: false, codeFits: true, hasError: true, hasDescription: false, descriptionFits: true },
  { given: 3, repeated: false, unknown: false, stateValid: true, hasCode: false, codeFits: true, hasError: true, hasDescription: true, descriptionFits: true },
  { given: 3, repeated: false, unknown: false, stateValid: true, hasCode: true, codeFits: true, hasError: true, hasDescription: false, descriptionFits: true },
  { given: 3, repeated: true, unknown: false, stateValid: true, hasCode: true, codeFits: true, hasError: false, hasDescription: false, descriptionFits: true },
  { given: 3, repeated: false, unknown: true, stateValid: true, hasCode: true, codeFits: true, hasError: false, hasDescription: false, descriptionFits: true },
  { given: 2, repeated: false, unknown: false, stateValid: false, hasCode: true, codeFits: true, hasError: false, hasDescription: false, descriptionFits: true },
  { given: 2, repeated: false, unknown: false, stateValid: true, hasCode: true, codeFits: false, hasError: false, hasDescription: false, descriptionFits: true },
  { given: 3, repeated: false, unknown: false, stateValid: true, hasCode: true, codeFits: true, hasError: false, hasDescription: true, descriptionFits: true },
  { given: 3, repeated: false, unknown: false, stateValid: true, hasCode: false, codeFits: true, hasError: true, hasDescription: true, descriptionFits: false }
)
```

### The return page runs only its own hashed script, sends no referrer and loads nothing else

The query carries a one-time code; no other script, no referrer and no
other request may see it.

```quint
type ReturnPage = { scripts: int, onlyItsHash: bool, sendsReferrer: bool, loads: int }

pure def returnPageSealed(page: ReturnPage): bool =
  page.scripts == 1 and page.onlyItsHash and not(page.sendsReferrer) and page.loads == 0
```
