# Workflows

| Workflow | Trigger | What it does |
| --- | --- | --- |
| [`android-ci.yml`](android-ci.yml) | push to `main`, any pull request, manual | Compiles the `github` flavor (debug and release) on JDK 17 with pinned NDK/CMake, checks translation consistency, runs the JVM unit tests, and uploads the APKs and the test report as artifacts. |
| `MiAuto E01 source and API 22` in [`android-ci.yml`](android-ci.yml) | Same Android CI triggers | Builds the E01 Java and native helpers and runs CarLink checks on Android 5.1 without an APK. The private base APK can be verified locally with `scripts/e01-usb-ble/verify_source.py`. |
| [`pages.yml`](pages.yml) | push to `main` touching `site/**`, `scripts/build_site.py` or itself; manual | Regenerates `site/` from `site/content.json` and deploys it to GitHub Pages. |

## Secrets

None. The CarWith / CarLink SDK dex that CI would otherwise need cannot be carried as a
repository secret: Actions secrets are capped at **48 KB** and the dex is about 7 MB.

Public CI builds and tests with the committed SDK stubs. Its APK artifacts are for
compile and R8 verification. A local build needs an authorized `app/libs/icar-sdk.dex`
to connect to CarLink phones.

If a runner already has `app/libs/icar-sdk.dex` on disk (a self-hosted runner, or a step
that provisions it), the build picks it up automatically and the artifact is functional;
the workflow logs which of the two paths it took.

## Notes

- CI does **not** sign release APKs. `key.properties` and the keystore are untracked by design,
  so the `githubRelease` artifact is an unsigned R8/shrinking check rather than a distributable.
  Release assets on the releases page are built and signed locally.
- Only the `github` flavor is built. The `playstore` flavor is not covered here.
