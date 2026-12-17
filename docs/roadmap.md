# Roadmap

## Established foundations

Native Android sessions use a real PTY, an owned foreground service and a
Compose terminal workspace. ARM64 native Linux workspaces use pinned PRoot
images, separate durable files and structured management tools. The starting
scope is recorded in the [foundation decision](decisions/0001-foundation.md) and
the [standalone Linux decision](decisions/0002-linux-environments.md).

The separate Alpine VM boots a pinned unkernel runtime and has private disk,
opt-in package downloads and an explicit save/stop path. Device tools use
visible Android controls with normal permission gates. Explicit Shizuku/root
and root-chroot modes are separate from the default app-UID terminal; don't
count them as ordinary-device capabilities. See [architecture](architecture.md).

## Next acceptance gates

1. **Phone behavior.** Verify the current APK on ARM64 across terminal input,
   Arabic, larger text, real IME and Activity/background transitions. Record
   what worked and what was not exercised.
2. **Real daily workflows.** On disposable fixtures, verify native guest
   install/retry, package operations, files and backup round trips. Separately
   verify WebView JSPI, VM package/download gates, recovery and disk persistence.
3. **Device and policy differences.** Exercise denied permissions, missing
   hardware, OEM panels and background limits. Privileged modes require a
   separately authorized test target; keep ordinary-device and root results apart.

## Not implemented commitments

SSH/SFTP profiles, authenticated existing-Termux integration and a Termux-style
native package prefix remain future possibilities. Do not promise attaching
arbitrary Termux tabs, broader guest networking, Android APK commands in the VM,
or background/device authority without a separate permission model and tests.
Evaluate another terminal engine only for a measurable gap, comparing real input,
text rendering, sustained output, memory and power before changing the adapter.
