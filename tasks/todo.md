# Relay auto-setup: users bring their own Cloudflare, MCPserved does the rest

Goal: a user with a Cloudflare account clicks once; MCPserved deploys the relay to
THEIR account and wires URL + room into the phone, the desktop and every AI host.
No env vars, no wrangler, nothing of the owner's involved. GitHub needs nothing
(public releases, no login); no GitHub work is planned.

## Decisions needed before coding
- [ ] Room token: derive it from the pairing key (HKDF) so phone and desktop agree
      with zero transfer. Existing pairings keep their random token and send it back
      once, in the pairing reply. (Recommended.)
- [ ] Cloudflare auth: Cloudflare offers third parties no OAuth for Workers deploys;
      `wrangler login` uses wrangler's own client id, and reusing it is unsupported.
      Plan instead: (a) open Cloudflare's pre-filled "create API token" page with
      the exact permissions, user pastes once; (b) if `wrangler` is on PATH, offer
      `wrangler login` + deploy as the browser-sign-in path.
- [ ] Pairing payload gains an optional `relay` field; old clients ignore it.

## Work
- [ ] 1. Extract the deploy logic (account, subdomain, upload, route) to shared Kotlin
      (shared/ module exists) with unit tests against a fake Cloudflare API.
- [ ] 2. Desktop: "Set up relay" on Devices/Set up. Token page deep link, paste, deploy,
      progress, errors in plain words. Token stored in the OS credential store.
- [ ] 3. Pairing: carry relay URL desktop->phone (QR) and room phone<->desktop;
      desktop persists them and passes them to `mcpserved install` automatically.
- [ ] 4. AI Hosts install writes MODE/URL/ROOM itself; remove the copy-paste env-var string.
- [ ] 5. Phone side: reuse the shared deployer; same flow, same wording.
- [ ] 6. Live verification against a real Cloudflare account (needs a token from the
      user, via the session's secure credential form); fix what breaks; delete the
      "unverified" disclaimers only after it passes.
- [ ] 7. Docs: remote-access.md, relay/cloudflare/README.md, README, plus regression tests.

## Not possible, so not promised
- Creating a Cloudflare account for the user, or skipping their consent step.
