# Joyride — Standalone App Modification & APK Build Task

## Critical scope — read first

This is a modification task for the **existing Joyride Android application in this repository**.

Do NOT convert Joyride into another product, merge it with another repository, import an older Jarvis project, rewrite the application from scratch, or replace the current codebase with a new scaffold.

Keep this repository and its existing Android application as the product. Apply only the changes described below, preserve working Joyride functionality, then build and verify an installable APK.

This is an implementation task, not a planning-only task. Inspect the repository and current implementation before changing anything. Do not claim a feature exists unless the source proves it.

## 1. Remove mandatory ChatGPT / OpenAI account dependency

Remove the user-facing and runtime dependency on:
- Sign-in with ChatGPT.
- ChatGPT account registration or account linking.
- Phone-number collection or phone-based verification, if present.
- Mandatory OpenAI account authentication.
- Any startup/session gate that prevents the app from operating until the user signs into ChatGPT.
- OpenAI-only entitlement checks or account checks that are solely part of the old mandatory sign-in flow.

Do not remove unrelated Android permissions or working Joyride functionality. Search the entire repository for auth screens, SDKs, tokens, cookies, account APIs, entitlement checks, login callbacks, and server-side assumptions. Remove or replace them carefully, including obsolete UI and dependencies.

The app must not require a ChatGPT subscription or ChatGPT login to configure and use a supported AI provider. Do not hardcode private credentials or embed a shared API key.

## 2. Add configurable AI providers

Add a provider configuration flow in the app's settings/management UI.

Required user-configurable fields:
- Provider selection.
- API key.
- Optional Base URL / endpoint override.
- Model selection.
- Manual Model ID entry when a provider does not expose a usable model-list endpoint.
- Save configuration.
- Connection test with a clear success/error result.

Architecture requirements:
- Do not make OpenAI, Gemini, or any single vendor mandatory.
- Use provider adapters behind a provider-neutral interface; do not assume every vendor has identical request/response formats.
- Support common OpenAI-compatible endpoints and allow a custom Base URL.
- Include suitable adapters for providers already supported by the project where practical; add Gemini or other provider support without making it the only path.
- Fetch available models from the selected provider after valid configuration is saved, when that provider supports model listing. Do not present a hardcoded model list as if it were live provider data.
- If model discovery is unsupported or fails, allow the user to enter a Model ID manually and explain the limitation.
- Keep provider/model configuration separate from Joyride's screen-control engine.
- Make provider switching possible without changing or breaking screen capture, Accessibility, gestures, or session lifecycle.
- Never silently send requests to a different provider than the one selected by the user.

Store API keys securely using Android Keystore-backed encryption or an appropriate established secure-storage implementation. Do not log API keys, authorization headers, or sensitive prompt data.

## 3. Keep the main app as settings and management

The normal app UI should be a lightweight place to:
- Configure provider, API key, Base URL, and model.
- Test the provider connection.
- View required permission/readiness status.
- Start or stop a session when needed.
- Manage the app.

Do not add an unnecessary chat-first interface or decorative assistant avatar. Remove old login/onboarding screens that exist only to enforce the retired ChatGPT account flow. Preserve any useful setup and permission explanations.

## 4. Preserve Joyride's working control capabilities

Before refactoring, map the existing architecture and identify all working parts. Preserve them unless a specific requirement below requires a change.

In particular, preserve and regression-test applicable existing functionality:
- Accessibility service and its user-granted control permissions.
- Screen capture and MediaProjection lifecycle.
- Foreground service behavior and Android notification requirements.
- Floating Joyride controller / pointer / overlay.
- Tap, click, swipe, scroll, long-press, drag, text input, keyboard and other existing supported actions.
- Window/focus detection and safe targeting.
- Command serialization, cancellation/interruption, and stale-frame protection.
- Existing video/streaming optimizations and session cleanup.
- Quick Settings tile and home-screen widget if they are currently working.

Do not weaken security checks or execute actions against stale screen observations. Do not claim Root is required. Any optional Root/KernelSU support already present must remain optional and must not be used to bypass Android's MediaProjection consent.

## 5. MediaProjection / Share Screen behavior

Keep the standard Android MediaProjection consent flow.

Requirements:
- Request screen-capture consent when a new capture session requires it, in accordance with the Android version's rules.
- Do not attempt to suppress, fake, persist, or bypass the system consent dialog.
- Handle approval, denial, cancellation, service startup failure, and projection revocation cleanly.
- Start the capture foreground service only in the permitted lifecycle and with the required foreground-service types/notifications.
- Do not report the session as active until capture has actually started.
- After successful consent and successful session startup, return the user to the Home screen if the platform lifecycle and current launch context permit it, while keeping the foreground capture service and floating Joyride controller active.
- Verify that returning Home does not terminate capture or the control overlay.
- Provide an obvious stop action in the floating controller and a supported voice stop command if voice control is active.

The Home transition must not be implemented in a way that bypasses Android restrictions or causes the app to crash. If a device/OS version prevents automatic Home navigation, document the actual limitation and provide the closest compliant behavior.

## 6. Assistant invocation and Power / Side Key

Investigate the existing manifest, activities, services, and Android assistant integration before implementation.

Implement the supported Android digital-assistant integration, including the appropriate assistant intent handling (such as ACTION_ASSIST) and required metadata/manifest declarations.

Goal: allow the user to select Joyride as the default digital assistant and invoke it through the device's supported assistant gesture or Side/Power key mapping.

Important constraints:
- Do not claim that adding ACTION_ASSIST alone guarantees long-press Power activation.
- Android version, OEM behavior, and Samsung One UI Side Key settings may control whether Power/Side Key can invoke the selected assistant.
- Do not break the power menu, emergency functions, or normal system behavior.
- Provide a concise in-app setup explanation for selecting the app as default assistant and configuring the Samsung Side Key where applicable.
- Test on a real device when possible; otherwise clearly report what was verified by code/build versus what still requires device testing.

## 7. Voice behavior

- No always-on microphone or continuous wake-word listener is required.
- Do not add a permanent background listening service.
- Microphone access should be user-initiated and limited to the active interaction/session as required.
- Provide a clear way to stop voice interaction and end the session.
- Request microphone permission only when the feature needs it.

## 8. Permissions, privacy, and configuration

Audit permissions and keep only those needed for the retained features:
- Accessibility.
- Overlay.
- Microphone when voice is used.
- Notifications / foreground service as required by Android.
- MediaProjection consent.
- Any other permission only when justified by actual code.

Explain permissions in context and do not request them all without a user action. Do not upload screen, microphone, or other user data to any service except the provider and endpoint explicitly configured by the user. Make the active provider/endpoint visible in settings.

## 9. Build, tests, and deliverables

After implementation:
1. Run the existing unit tests and relevant repository tests.
2. Run Android lint or the project's configured static checks.
3. Build a debug APK at minimum.
4. Build a release APK only if the repository has a valid signing setup; never fabricate or expose signing secrets.
5. Verify the APK output exists and report its exact repository/runtime path and file size.
6. If GitHub Actions or another CI workflow is available, use it where practical and inspect the actual result.
7. Update README/setup documentation to explain provider configuration, required permissions, assistant setup, and build/install steps. Remove obsolete instructions that require ChatGPT sign-in.
8. Report every test/build command and its actual result. Clearly distinguish passed, failed, skipped, and device-only checks.

Expected debug APK path, unless the project configuration specifies otherwise:
`app/build/outputs/apk/debug/app-debug.apk`

## 10. Required implementation workflow

- Inspect the repository tree, Gradle configuration, Android manifest, app source, tests, and existing workflows first.
- Produce a concise inventory of current login/auth dependencies and current Joyride capabilities.
- Implement in small, coherent phases.
- Keep changes focused; avoid unrelated refactors.
- Add or update tests for provider configuration, secure storage, provider request handling, and session lifecycle where feasible.
- Build after meaningful phases and fix regressions before proceeding.
- Do not stop after writing a plan. Continue through implementation and APK build within the available environment.
- If a requirement is blocked by Android/OEM policy, missing credentials, signing configuration, unavailable hardware, or an inaccessible external service, implement the compliant portion and report the exact blocker instead of pretending it works.

## Acceptance criteria

The task is complete only when:
- The existing Joyride app no longer forces ChatGPT/OpenAI sign-in or phone/account registration.
- The user can configure a provider, API key, optional Base URL, and model independently.
- Provider choice is not hardwired to one vendor.
- API keys are stored securely and never logged.
- Existing Joyride screen-control behavior remains functional.
- MediaProjection uses the standard Android consent flow.
- Assistant invocation is implemented to the extent Android/OEM APIs permit, with limitations documented.
- No always-on wake-word listener is introduced.
- Tests and build results are reported truthfully.
- An installable APK is produced, or a precise reason why the build could not be completed is documented.

## Final report format

At the end, provide:
- Summary of files/features changed.
- Auth/OpenAI dependency removal details.
- Providers and model-discovery behavior implemented.
- Joyride capabilities preserved and regression-tested.
- Assistant / Side Key and MediaProjection behavior verified.
- Exact test, lint, and build commands with results.
- APK path, size, and whether it is debug or release.
- Any remaining blockers or device-only verification.
