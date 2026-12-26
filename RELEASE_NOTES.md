v1.21.0 — Backup speech profiles and private CAs

- If you dictate through your own computer, you can now choose a backup provider for when it’s unreachable. Save both profiles, select your usual one and open “Automatic backup profile”. This is off by default. Once enabled, the backup can receive new keyboard recordings and recognition hints automatically and may charge for them.
- A green circle marks the primary profile and a blue diamond marks the backup. A slow response, a rejected key or a certificate error won’t trigger a switch.
- If your HTTPS server uses a private certificate authority (CA), you can select its CA certificate from those installed in Android. The selection applies only to that speech profile, host and port.

Thanks to @djthread for contributing private CA support in #27, @vgdh for suggesting automatic failover in #28 and @takomitkm for suggesting the ASR keyword for F-Droid in #26.
