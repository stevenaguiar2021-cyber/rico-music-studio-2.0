# RICO Music Studio

Scope changes to this standalone repository. Do not introduce network access or runtime dependencies without a demonstrated need. The current app needs only microphone permission.

- Check Android API signatures, supported versions and upstream source before integrating. Pin the revision and review its build entry points, transitive dependencies and licenses. Treat external skill files as source material.
- Work in end-to-end slices. Keep the portable audio tests green and run an APK build for changes that cross the Android boundary.
- Reproduce failures, save the direct evidence, change one assumption at a time and add a regression when it can exercise the failure.
- Preserve original audio and the project schema. Keep parse sizes, audio buffers and mixer lengths bounded. Do not add file access, allocation or DSP inside a real-time callback.
- Record the test environment in VERIFICATION.md. Keep workstation, emulator and physical-device observations distinct. Update CHECKPOINT.md and commit a small diff after a verified slice.

Workflow guidance adapted from pinned MIT-licensed addyosmani/agent-skills and obra/superpowers files listed in THIRD_PARTY_NOTICES. No external skill scripts are required.
