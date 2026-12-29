# Jitsi: Connector for eXo Web Conferencing

Jitsi is a provider for Web Conferencing that allows to organize 1 to 1 and group calls inside eXo platform.

## Settings

Set these properties in `exo.properties`.

| Property | What it is for | When it is not set |
|---|---|---|
| `webconferencing.jitsi.external.secret` | Signs and verifies the tokens the platform and the call service exchange. The call service (`EXO_JWT_SECRET`) uses the same value: a new random value of at least 32 characters, for example the output of `openssl rand -base64 48`. The `EXO_JWT_TOKEN` of the recorder that uploads recordings is a token signed with it: sign it again when the value changes. | The Jitsi connector is not registered and an error line names the property. The rest of the platform starts normally. The same applies to a value under 32 bytes. |
| `webconferencing.jitsi.internal.secret` | Signs the tokens of the platform's own Jitsi requests. A configured value has at least 32 characters and is the same on every node of a cluster. | One is generated, stored encrypted in the global settings and shared by the nodes of a cluster. The same applies to a value under 32 bytes. Until it is ready, the Jitsi requests that need it are answered as unavailable. |
| `webconferencing.jitsi.url` | The address of the call service. | The default address of the configuration is used: set it to your call service. |
| `webconferencing.jitsi.active` | Enables the connector. | `true` |

## Upgrade

Before upgrading, set `webconferencing.jitsi.external.secret` on the platform to a new random value, set the same value on the call service (`EXO_JWT_SECRET`) and sign the `EXO_JWT_TOKEN` of the recorder again with it, then restart them together. A call page that is open during the upgrade has to be reloaded.
