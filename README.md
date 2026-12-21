# Sodioid

Goal: an Andarium-style Android 17 VM for Android phones, no host root.
A native Linux kernel running in-process (UML-style) plus guest userspace
running natively on the CPU, with GPU via the host's Vulkan driver.

## Step 1: device probe

`dist/sodioid-probe.apk` checks whether the phone allows what the engine
needs (seccomp trapping, ptrace, executing code from memfd, Vulkan, cutout
geometry). Install it, open it, tap **Copy** and send the report.

Build: `ANDROID_HOME=/path/to/sdk probe/build.sh`
