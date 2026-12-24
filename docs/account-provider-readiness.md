# Account provider readiness

Keep SWAY_ACCOUNTS_ENABLED disabled until the following checks pass in a dedicated test environment. Guest discovery must remain available.

## Existing email authentication
- Configure Supabase public key as SUPABASE_PUBLIC_KEY and project URL as SUPABASE_URL. Never ship the service role key to mobile clients.
- Configure SMTP and a six-digit email OTP template.
- Confirm rate-limit bindings and test sign-in, rotation, logout, offline recovery and revoked sessions on both native platforms.

## Google and Apple integration plan
- Register actual Android application ID and signing fingerprints, iOS bundle ID and OAuth client identifiers.
- Configure Google and Apple providers in Supabase with exact authorized redirect URLs. Keep provider secrets in server-side configuration.
- Use platform-supported authentication with authorization code and PKCE where applicable; validate state, nonce, issuer and audience through the provider and Supabase. Do not implement custom token verification using untrusted claims.
- Store only refresh credentials in existing device-only vaults; do not log tokens or authorization codes.
- Test cancellation, replay, account linking, duplicate emails, revoked consent and logout. Do not automatically merge accounts based only on matching email.
- Implement account deletion and provider revocation requirements before production release.

No OAuth provider is enabled or implemented by this document. Confirm actual platform identifiers and provider configuration before implementing the native flows.
