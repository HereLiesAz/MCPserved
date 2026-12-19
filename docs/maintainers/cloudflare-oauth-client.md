# Registering the Cloudflare OAuth client

One-click relay setup signs the user in to **their own** Cloudflare account with a single
OAuth client that belongs to the project. Until its id is set, builds fall back to the
`wrangler` sign-in. Do this once, as a maintainer.

## What the app expects

| Setting | Value |
| --- | --- |
| Grant type | `authorization_code` |
| Token endpoint auth | `none` (public client, PKCE S256 is required) |
| Redirect URI | `http://127.0.0.1:19284/cloudflare/callback` |
| Scopes | `workers-scripts.edit`, `workers-scripts.metadata_read`, `account-settings.read`, `memberships.read` (what the app requests); `workers-observability.read` and `workers-tail.read` (optional, for debugging) |
| Visibility | **public** (permanent; needs a verified client URL domain, a logo and a client name) |

Cloudflare supports only Authorization Code for self-managed third-party clients; the device
flow is reserved for its own clients, which is why MCPserved cannot reuse `wrangler login --device`
without Node.

## Steps

1. Cloudflare dashboard, **Manage account > OAuth clients > Create client**, with the values above.
   Or `POST /client/v4/accounts/$ACCOUNT_ID/oauth_clients` with an API token that has
   *OAuth Clients Write*.
2. Verify the client URL's domain, then **Change visibility** to public.
3. Put the client id in `desktop/src/main/resources/cloudflare-oauth.properties`
   (`client_id=...`). It is public by design; there is no secret. It is set to the registered
   client, `69203f83398d5c6d44df1b293c4cf4df`.
4. Run the relay setup once against a real account and confirm the scopes are sufficient.
   Adjust `CloudflareOAuth.SCOPES` if Cloudflare asks for more.

## Verified, and not

Checked against the live authorization endpoint without signing in: the client exists (a
made-up id returns `invalid_client`), the loopback redirect URI is accepted, and each scope
above is allowed (a scope the client lacks returns `invalid_scope`). The client is currently
private, so only members of the owning account can authorize it.

Not yet run: the browser approval, the token exchange, and the REST deploy against a real
account. Do that once before making the client public, and tighten any extra scopes first
(public visibility is permanent).
