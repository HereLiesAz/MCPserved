# Relay auto-setup: users bring their own Cloudflare, MCPserved does the rest

Goal: a user with a Cloudflare account clicks once; MCPserved deploys the relay to
THEIR account and wires URL + room into the phone, the desktop and every AI host.
No env vars, no wrangler, nothing of the owner's involved. GitHub needs nothing
(public releases, no login); no GitHub work is planned.

## Decisions needed before coding
- [x] Room token: derive it from the pairing key (HKDF) so phone and desktop agree
      with zero transfer. Existing pairings keep their random token and send it back
      once, in the pairing reply. (Recommended.)
- [ ] Cloudflare auth (corrected: Cloudflare DOES support OAuth for this):
      Primary = `wrangler login --device` (OAuth device grant; browser approve, no local
      callback port), then `wrangler auth token --json` yields a refreshed OAuth token
      (cfoat_...) for the existing REST deployer, or run `wrangler deploy` directly.
      Needs Node/npx on the machine; the user's own account, nothing of the owner's.
      Fallback (phone, or no Node) = pre-filled API-token page, paste once.
      Optional later: an official MCPserved OAuth client (Cloudflare "self-managed OAuth",
      authorization_code, scope workers-platform.write, needs a verified domain). That
      registers the project's identity in the owner's account. MCPserved is built to be
      used, not forked, so this is now a reasonable option: it would make sign-in one
      click with no Node needed. Needs the owner's decision (domain to verify, scopes).
- [x] Pairing payload gains an optional `relay` field; old clients ignore it.

## Work
- [x] 0. Node bootstrap (decided): if no usable Node >= 20 is found, download the official
      portable Node (pinned LTS, SHA-256 checked against nodejs.org SHASUMS) into MCPserved's
      own app-data dir. No admin rights, no PATH edits, nothing system-wide, fully removable.
      Used only to run wrangler. Same helper can serve the plugin launcher later.
- [ ] 1. Extract the deploy logic (account, subdomain, upload, route) to shared Kotlin
      (shared/ module exists) with unit tests against a fake Cloudflare API.
- [x] 2. Desktop: "Set up relay" on Devices/Set up. Runs `wrangler login --device`, shows
      the code, deploys, progress and errors in plain words. API-token paste as fallback
      (stored in the OS credential store). Node bootstrap is automatic (step 0).
- [x] 3. Pairing (QR relay field, derived room): carry relay URL desktop->phone (QR) and room phone<->desktop;
      desktop persists them and passes them to `mcpserved install` automatically.
- [ ] 4. AI Hosts install writes MODE/URL/ROOM itself; remove the copy-paste env-var string.
- [ ] 5. Phone side: reuse the shared deployer; same flow, same wording.
- [ ] 6. Live verification against a real Cloudflare account (needs a token from the
      user, via the session's secure credential form); fix what breaks; delete the
      "unverified" disclaimers only after it passes.
- [ ] 7. Docs: remote-access.md, relay/cloudflare/README.md, README, plus regression tests.

## Not possible, so not promised
- Creating a Cloudflare account for the user, or skipping their consent step (the OAuth
  approval is that step; everything after it is scripted).

## Status
Done and tested: Node bootstrap, wrangler runner, deployer sequencing, relay Worker bundled,
derived room (cross-checked vector on phone and desktop), QR relay field, desktop UI, McpServer
defaults. Remaining: 1 (shared deployer for phone; the phone still uses its own REST deployer),
4 (AI Hosts write MODE/URL/ROOM themselves), 6 (live Cloudflare verification), multi-account choice.

## One-click OAuth (approved)
Done in code: PKCE sign-in with a loopback redirect, REST deploy (no Node), automatic choice of
OAuth vs wrangler. Needs the owner: register the project OAuth client (docs/maintainers/
cloudflare-oauth-client.md), make it public (domain verification), set client_id.
