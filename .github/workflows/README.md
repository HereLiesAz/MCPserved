# Repository automation

<!-- central-workflow-outcomes:begin -->
## Workflow outcomes

Latest completed execution across refs. Append `&view=json` to a badge URL for the exact executor, run/attempt and links; `&view=run` opens the archive when available, otherwise native Actions.
Central outcomes and logs live on this repository's `workflow-outcomes` branch: `runs/<run-id>/<attempt>/` (primary) or `runs/1504479950/<run-id>/<attempt>/` (secondary). Local CI logs stay in native Actions.
After cloning a starter, verify the badge URL uses the new repository ID and confirm it in JSON when an outcome exists; sync refreshes inherited badge IDs. [Live progress and log delivery](https://github.com/HereLiesAz/workflows/blob/main/docs/WORKFLOW_OUTCOMES.md#live-progress-subscriptions) are relayed by the Worker without a reporting Actions run.
Central hand-off tracker runs do not count as execution. Reusable workflows are reported by their callers.
A grey unknown badge means no recorded outcome. No logs are stored in this README.

| Workflow | Execution | Outcome |
| --- | --- | --- |
| Build Desktop Executables | Central | [![Latest outcome](https://workflows.hereliesaz.workers.dev/outcome/1305527054?workflow=.github%2Fworkflows%2Fdesktop.yml)](https://workflows.hereliesaz.workers.dev/outcome/1305527054?workflow=.github%2Fworkflows%2Fdesktop.yml&view=run) |
| Release MCP bundle | Local | [![Latest outcome](https://workflows.hereliesaz.workers.dev/outcome/1305527054?workflow=.github%2Fworkflows%2Fmcp-bundle-release.yml)](https://workflows.hereliesaz.workers.dev/outcome/1305527054?workflow=.github%2Fworkflows%2Fmcp-bundle-release.yml&view=run) |
| Merged Build &amp; Release | Central | [![Latest outcome](https://workflows.hereliesaz.workers.dev/outcome/1305527054?workflow=.github%2Fworkflows%2Fmerged-build.yml)](https://workflows.hereliesaz.workers.dev/outcome/1305527054?workflow=.github%2Fworkflows%2Fmerged-build.yml&view=run) |
| Release skill bundle | Local | [![Latest outcome](https://workflows.hereliesaz.workers.dev/outcome/1305527054?workflow=.github%2Fworkflows%2Fskill-bundle-release.yml)](https://workflows.hereliesaz.workers.dev/outcome/1305527054?workflow=.github%2Fworkflows%2Fskill-bundle-release.yml&view=run) |
| Deploy static content to Pages | Local | [![Latest outcome](https://workflows.hereliesaz.workers.dev/outcome/1305527054?workflow=.github%2Fworkflows%2Fstatic.yml)](https://workflows.hereliesaz.workers.dev/outcome/1305527054?workflow=.github%2Fworkflows%2Fstatic.yml&view=run) |

<!-- central-workflow-outcomes:end -->
