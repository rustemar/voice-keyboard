v1.20.2 — Optional API key transfer

- To move keys to another device, select Include API keys under Recognition and post-processing. This option is off by default and resets after each export. Use version 1.20.2 or later on both devices. (#22)
- The JSON file is unencrypted. Anyone with a copy can use the keys. Save it in a private folder that does not sync.
- Export now accepts language parameters in server addresses and simple links to page sections. If a check fails, the warning identifies the field to review.
- When a recording is retried, its post-processing key is used only if the provider and server address still match.
