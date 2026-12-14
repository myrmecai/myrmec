# Software Expert Assistant Design

> **Status:** Approved design  
> **Date:** 2026-12-14  
> **Scope:** Java engine optional test-data seed; no MyWork UI change  
> **Related:** [OptionalDataSeedService.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java), [assistant.json](../../../control/engine/engine-core/src/main/resources/seed-data/optional/assistant.json)

## Goal

Create a second optional-data assistant named `Software Expert`. It uses the model family configured by `MYRMEC_TEST_PRIMARY_MODEL2_*` as its primary model, reuses the existing `coder` and `reviewer` sub-agent profiles from the `Fullstack Developer` assistant, and has the `git_push` tool available through the platform's normal approval behavior.

## Decisions

- Creation path is the Java optional-data seed, not a setup script or direct API call.
- Exact non-secret variables are `MYRMEC_TEST_PRIMARY_MODEL2_PROVIDER=ollama`, `MYRMEC_TEST_PRIMARY_MODEL2_ID=hy4:cloud`, and `MYRMEC_TEST_PRIMARY_MODEL2_ENDPOINT=http://localhost:11434/v1`; `MYRMEC_TEST_PRIMARY_MODEL2_API_KEY` is blank and remains env-only.
- The model is static-catalog based: `models.json` must contain an entry whose `modelId` matches `MYRMEC_TEST_PRIMARY_MODEL2_ID`. No dynamic env-created model is added.
- `MYRMEC_TEST_PRIMARY_MODEL2` becomes a recognized model env prefix with a compatibility mapper: `_MODEL_PROVIDER` → `_PROVIDER`, `_MODEL_ID` → `_ID`, `_MODEL_ENDPOINT` → `_ENDPOINT`, and `_MODEL_API_KEY` → `_API_KEY`.
- `Software Expert` uses the same `coder` and `reviewer` profiles as `Fullstack Developer`.
- `git_push` is included in the new primary profile's `toolCodes`.
- `git_push` remains an `IRREVERSIBLE` tool with normal user approval. It is not auto-approved and no credentials are added to source.
- The tagged `engine-core/.env` secrets are not read, copied, logged, or committed.

## Architecture

Generalize the optional assistant seed from one assistant to a small static assistant catalog. The existing `Fullstack Developer` assistant remains unchanged. The new catalog contains two assistant definitions:

| Assistant | Team | Primary profile | Sub-agent profiles |
|---|---|---|---|
| `Fullstack Developer` | `Fullstack Developer Team` | `primary` | `coder`, `reviewer` |
| `Software Expert` | `Fullstack Developer Team` | `software-expert-primary` | `coder`, `reviewer` |

`OptionalDataSeedService` iterates the catalog, creates or finds each assistant idempotently by team and name, attaches role bindings to the open draft harness, publishes the draft, and generates the harness command policy. Existing published assistants are left frozen.

The workspace-team reconciliation remains tied to the existing `Fullstack Developer Team`, so both assistants inherit the same optional workspace configuration.

## Static seed files

### `models.json`

Add one non-secret static model entry for the primary model of `Software Expert` with `code` = `software-expert-primary`, `name` = `Software Expert Primary`, `provider` = `ollama`, `modelId` = `hy4:cloud`, and `apiEndpoint` = `http://localhost:11434/v1`. Its `code` is referenced by `software-expert-primary.defaultModel`.

The entry includes the standard catalog metadata: default parameters, prices, context/output token limits, and model capabilities. No API key is stored in JSON.

### `agent-profiles.json`

Add a `software-expert-primary` profile with:

- `name`: a unique display name for the new primary profile.
- `defaultModel`: `software-expert-primary`, the `models.json` `code` for `MYRMEC_TEST_PRIMARY_MODEL2_ID=hy4:cloud`.
- `toolCodes`: the same tool set as the existing primary profile, including `git_push`.
- `approvalPolicy`: `null`, preserving platform defaults.
- `interactionMode`: `CONVERSATIONAL`.
- A system prompt that describes the Software Expert orchestrator and states that pushing requires normal user approval.

### Assistant catalog

Replace the single-assistant seed shape with a list of assistant definitions, or add an equivalent second catalog file consumed by `OptionalDataSeedService`. Each definition contains the assistant name, description, team, and role bindings. This is a structural seed-format change only; runtime assistant behavior is unchanged.

## Java seed changes

`OptionalDataSeedService` changes:

- `MODEL_ENV_PREFIXES` includes `MYRMEC_TEST_PRIMARY_MODEL2` in addition to `MYRMEC_TEST_PRIMARY`, `MYRMEC_TEST_SUBAGENT1`, and `MYRMEC_TEST_SUBAGENT2`.
- `env(...)` resolves the compact `MYRMEC_TEST_PRIMARY_MODEL2_*` key names through the compatibility mapper while preserving all existing `*_MODEL_*` names for other prefixes.
- `seedModelProviders()`, `seedSecretsAndConnectionConfigs()`, and `seedModels()` iterate the expanded prefix list without further changes.
- `seedAssistant(...)` iterates all assistant definitions and applies the existing create/find, harness binding, publish, and command-policy logic for each.
- `seedTeams(...)` continues to use the existing `Fullstack Developer Team` as the workspace-enabled team.
- Loading code accepts the generalized assistant catalog shape. Existing single-assistant JSON can be renamed or adapted to a list without changing the stored assistant semantics.

## Error handling

- Missing or blank `MYRMEC_TEST_PRIMARY_MODEL2_PROVIDER` / `MYRMEC_TEST_PRIMARY_MODEL2_ID` behaves like the existing model prefixes: the seed skips that model.
- A configured `MYRMEC_TEST_PRIMARY_MODEL2_ID` with no matching `models.json` entry logs the existing warning and skips the model.
- Existing published assistants are not mutated; their harnesses remain frozen.
- Command-policy generation remains best-effort and deferred on failure, as it is today.
- Secrets and API keys continue to come only from `Environment`; they are never serialized into seed JSON or logs.

## Testing

Add focused Java tests for:

1. `MODEL_ENV_PREFIXES` contains `MYRMEC_TEST_PRIMARY_MODEL2`.
2. The generalized assistant seed loader reads both assistant definitions.
3. `Software Expert` role bindings include one `PRIMARY` role for `software-expert-primary`, plus `coder` and `reviewer` sub-agent roles.
4. The `software-expert-primary` profile includes `git_push`.
5. Normal approval is preserved: the profile has no explicit `git_push` auto-approve override.

Run the full `engine-core` Maven test suite and `git diff --check`. No SDK or MyWork tests are required unless shared seed behavior changes.

## Non-goals

- No MyWork UI changes.
- No new assistant REST endpoints.
- No new runtime capability model.
- No dynamic model creation from environment variables.
- No auto-approval or force-push behavior.
- No direct read/use of the tagged `.env` file during implementation.
