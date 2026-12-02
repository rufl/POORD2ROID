# Changelog

Release artifacts contain the Android port and launcher only. They do not contain game data, firmware, keys, saves, or protected game content.

## [v0.8.0] — 2026-12-02

### Mali-G77 / ARM64 Performance Overhaul (Tiers 1–3)

- **Mali GPU & TBDR (`nvn_vulkan*.inc`, `nvn_vulkan.c`):**
  - Restored Mali AFBC eligibility by deferring `VK_IMAGE_USAGE_STORAGE_BIT` until first storage-image bind (lazy promotion with safe deferred retirement) and transitioning normal render targets, sampled textures, and transfer images to optimal Vulkan layouts (`COLOR_ATTACHMENT_OPTIMAL`, `DEPTH_STENCIL_ATTACHMENT_OPTIMAL`, `SHADER_READ_ONLY_OPTIMAL`, `TRANSFER_*`), falling back to `GENERAL` only on same-draw feedback.
  - Gated per-pass `VK_QUERY_TYPE_OCCLUSION` behind lazy arming (`lazy_occlusion_query=1`), avoiding unconditional `SAMPLES_PASSED` stalls when counters are not queried.
  - Added smart `OP_BARRIER` NVN flag decoding (`smart_barrier=1`) with coalesced `SHADER_WRITE -> HOST_READ` barriers, plus TBDR `LOAD_OP_DONT_CARE` (full-screen cover detection) and `STORE_OP_DONT_CARE` (command-stream lookahead dead-attachment discard).
  - Tightened descriptor set layout `stageFlags` to the single actual shader stage and enabled optional `VK_KHR_push_descriptor`, `VK_KHR_shader_float16_int8`, `VK_KHR_16bit_storage`, `VK_KHR_8bit_storage`, `VK_EXT_extended_dynamic_state`, `VK_EXT_extended_dynamic_state2`, and `VK_EXT_vertex_input_dynamic_state` when reported by the device.
  - Retained warmed `VkPipeline` objects in `graphics_pipelines[]` with serial Mali warm-up enabled, and replaced the linear shader lookup list with a 2048-bucket hash index.
  - Rewrote the Vulkan sharpening pass to a branchless 3-tap `mediump` (FP16) shader with interpolated UVs, thermal bypass (`>= THERMAL_STATUS_MODERATE`), `VK_KHR_push_descriptor`, and opt-in hardware `preTransform` rotation (`pre_rotate=0` default, preserving the upright identity layout out of the box).
- **CPU, Memory & Scheduler (`nvn_vulkan*.inc`, `hle_svc.c`, `hle_thread.c`, `nvn_dirty.c`, `performance_hint.c`, `cpu_affinity.h`, `D2RActivity.java`):**
  - Enabled `HOST_CACHED` Vulkan host memory (`cached_host_memory=1`) with batched `vkFlushMappedMemoryRanges()` before queue submission and batched `vkInvalidateMappedMemoryRanges()` on fence completion.
  - Split the buffer cache into an isolated small-buffer pool (`<= 64 KiB`, 16 MiB cap) and large-buffer LRU (96 MiB cap); added a compact 4 MiB UBO ring arena (`compact_ubo_arena=1`) and hardware ARMv8 CRC32C hashing (`__builtin_arm_crc32cd`).
  - Eliminated `process_vm_readv` syscalls in snapshot/compose/UB updates via direct owned guest-heap copies under a thread-local rwlock batch lease (`dm_android_guest_heap_lease_begin/end`).
  - Reduced default async batch slots (`DM_VK_BATCH_SLOTS`) from 8 to 4, widened pending-write Bloom filter coverage to 32 MiB (64 KiB blocks), added reverse-scanned flat copy arrays and O(1) pending-unknown counters, and replaced per-binding descriptor mutex copies with an incremental dirty-tracked recording-thread mirror and `c0`/`c2` shadows.
  - Added lock-free O(1) 1 MiB radix lookup tables in `mtl_addr()` and `nvn_dirty.c:find()` with `max_gen` fast skips.
  - Added dynamic `cpuinfo_max_freq` Big/Little core affinity (`cpu_affinity.h`), progressive yield backoff in `hle_thread.c`, ADPF single-TID fallback, `setSustainedPerformanceMode(true)`, API 33+ `GameManager.setGameState(MODE_GAMEPLAY_UNINTERRUPTIBLE)`, and `PowerManager` thermal status forwarding; disabled `write_trace` by default on non-diagnostic builds.
- **Toolchain & Shader Pipeline (`host_link.py`, `generate_entry.py`, `build.py`, `build_shaders.py`):**
  - Slimmed `dm_android_context_entry` cache-hit assembly path (removed serializing `ldar` and unused 48 B frame on hit).
  - Built release `libdmandroid.so` with `-O3 -march=armv8.2-a+crypto+dotprod+fp16+crc -moutline-atomics -mtune=cortex-a78 -ffunction-sections -fdata-sections -flto=thin -fuse-ld=lld -Wl,-O2 -Wl,--gc-sections -Wl,-Bsymbolic-functions`, `llvm-strip --strip-unneeded`, and `android:debuggable="false"` default on `--game-run`.
  - Added `--mali-preset` (`--precision reduced --host-subgroup-size 16 --optimize --validate`) and `--relax-fp16-list` to `build_shaders.py`.
  - All major runtime optimizations remain A/B-toggleable via `perf.conf` or `DM_VK_*` environment variables.

### Packaging & Verification

- Complete `--game-run` package-only release APK retained with Java launcher/game activity, `classes.dex`, `android-ui-overlay-v110` (`normal`/`large`) touch-layout migration profiles, MaliSX2 0.6.1, PanVK JimVulkan r10, and Mesa Turnip v27.0.0-20261126.
- APK metadata: `versionName=0.8.0-android-port`, `versionCode=800`, `android:debuggable=false`, size `37,634,604` bytes (`libdmandroid.so` stripped to `1,738,848` bytes), SHA-256 `bf24d1f7d9f9c4cfe8cbd305151bfeba0cf6e089a076424cb7a3e91670b26228`.
- APK v3 signature verified with certificate SHA-256 `4832e0a9cbd08999c2279be1fc3c5d3ccc8c0b2b64f190e2dd4c275355689794` (same key as v0.7.8/v0.7.9/v0.7.9.1; installs over them without reimporting game data or losing saves); 16 KiB `zipalign` verified.
- No Android device was attached for a matched A/B run; this release makes no measured FPS claim.

## [v0.7.9.1] — 2026-11-26

### Android Vulkan

- Request color-attachment swapchain images only when supported, and use the corresponding acquire semaphore stage for sharpening. Give each fenced submission slot its own descriptor set and track the source image access through the shared layout code.
- Scale and sharpen in one render pass without loading old swapchain contents. Clear letterbox bars inside that pass, and retain the linear-blit path when sharpening is off, bypassed, or unavailable.
- Report completed GPU spans for scene work, linear blit, and sharpening separately in Diagnostics.
- APK metadata: `versionName=0.7.9.1-android-port`, `versionCode=709`, size `42,123,820` bytes, SHA-256 `29c7a1e440cdf2f0667b52b92f8dbf6237091951e475061f3de8c44c4eb0ee83`. Same signing certificate as v0.7.9; install over it without reimporting game data.
- ARM64 build and APK v3 signature verified. The 70% render-scale comparison with sharpening off and at 0.1 has not been run on the Xiaomi 11T.

## [v0.7.9] — 2026-11-26

### Android Vulkan performance

- Hardened the adaptive sharpening fallback: after GPU overload it stays bypassed for 10 seconds and requires 3 seconds at or below 18 ms before resuming.
- Expanded the bounded host-visible buffer cache eligibility from 8 MiB to 16 MiB while retaining the 64 MiB LRU cap, reducing repeated allocations during texture and snapshot streaming without increasing the cache budget.
- Audited render-pass reuse: compatible identical attachment/framebuffer keys remain coalesced, while image-layout and write hazards still close passes explicitly instead of using unsafe broad merging.

### Packaging

- Complete `--game-run` package-only APK retained with MaliSX2 0.6.1, PanVK r10, Turnip v27.0.0-20261126, touch-layout migration profiles, transparent FPS overlay, and adaptive sharpening.
- APK metadata is `versionName=0.7.9-android-port`, `versionCode=709`, size `42,123,820` bytes, SHA-256 `dad486b90b46f0e6bc44155da05dd895ff98b553f72801d88885c31bd0268960`. APK signing uses the v0.7.8 certificate `4832e0a9…`.


## [v0.7.8] — 2026-11-26

### Android presentation, sharpening, and driver refresh

- Kept the v0.7.7 identity-preferred surface transform fix so the landscape framebuffer, touch overlay, and cursor remain upright.
- Added a persistent sharpening control to the Android menu: Off/Low/Medium/High presets plus custom strength adjustment, profile persistence, localized labels, and accessible +/- descriptions.
- The Vulkan sharpen pass maps the selected source crop to the destination rectangle, preserves cleared letterbox pixels, falls back to the linear blit on initialization/resource failure, and caches swapchain framebuffers and descriptor resources so enabled sharpening does not allocate Vulkan objects every frame.
- Refreshed bundled drivers to MaliSX2 0.6.1 and Mesa Turnip v27.0.0-20261126. PanVK r10 was already the latest pinned release and remains unchanged.
- Fixed Android startup parsing for the Java-persisted `handheld_`/`console_` sharpening keys. The previous build rejected `sharpen_preset` as an unknown launch setting before the game could start.
- Reduced the sharpening fragment pass to the direction whose result is actually used, removing discarded texture samples that amplified GPU stalls during camera movement while preserving the current output for every radius.
- Hardened the GPU-budgeted sharpening fallback: after bypassing above 30 ms, it stays off for 10 seconds and requires 3 seconds at or below 18 ms before resuming, preventing scene-transition spikes from immediately reintroducing stutters.
- Expanded the bounded host-visible buffer cache eligibility from 8 MiB to 16 MiB while retaining the 64 MiB LRU cap, reducing repeated Vulkan memory allocations during texture and snapshot streaming without increasing the cache budget.

### Packaging

- Complete `--game-run` package-only APK retained: Java launcher/game activity, `classes.dex`, normal/large touch-layout migration profiles, MaliSX2 0.6.1, PanVK r10, Turnip v27.0.0-20261126, and sharpening support.
- APK metadata is `versionName=0.7.8-android-port`, `versionCode=708`, size `42,123,820` bytes, SHA-256 `70c5dd20f9cc19283c8e726a65415764df778b4f68511655018a685c4e79d9c7`. APK signing uses the v0.7.8 certificate `4832e0a9…`; v0.7.7 remains signed by `d4cbe1c8…`.

## [v0.7.7] — 2026-11-24

### Android surface orientation fix

- Restored `preTransform = cap.currentTransform` directly in `nvn_vulkan.c`, matching the shipped v0.7.3/v0.7.4 behavior and the non-Android path (`vulkan_front.c` already uses `capabilities.currentTransform`). v0.7.5/v0.7.6 preferred `identity`, which rotated the already-upright window-space blit a second time on `ROTATE_90` devices, pushing the cursor and options Display tab off the visible canvas.
- `[vulkan-surface-transform]` log line prints supported/current/selected transform masks each session; `selected` now equals `current`.

### Packaging

- Complete `--game-run` package-only APK retained: Java launcher/game activity, `classes.dex`, normal/large touch-layout migration profiles, MaliSX2 0.6.0, PanVK r10, Turnip T30, ADPF changes, Display routing.
- APK metadata is `versionName=0.7.7-android-port`, `versionCode=707`, size `43,020,844` bytes, SHA-256 `c01ced9d34b645bb975bf0089ca1eb2e095800feac97339cd9506e6015277ddc`. APK signing verification passed with v3; signer certificate SHA-256 `d4cbe1c8322c1a0491583888d674557c89cd1629118660a93ae9bd11d357baf8` matches v0.7.6, so installing over v0.7.6 keeps app data. No Android device was connected for final visual confirmation.



## [v0.7.6] — 2026-11-22

### Android driver update

- Bundled MaliSX2 updated from 0.5.1 to 0.6.0 (`62d6d62423`); packaging verifies the upstream ZIP SHA-256 `55b17293a6e3ab089e2d255cc6741f574def4c241265547d4a5aaa01cb4047f8` and library SHA-256 `c1c8738fabd6a3b5a8c2d3d0a732b1498a0569251d22cf7f05cd50c81db176fb`.
- Kept the complete `--game-run` package-only APK, Java launcher/game activity, normal/large touch-layout migration profiles, ADPF changes, PanVK r10, Turnip T30, Display routing, and recent native performance work.
- APK metadata is `versionName=0.7.6-android-port`, `versionCode=706`, size `43,020,844` bytes, SHA-256 `9e7a3be222a301da82364f456290afe68955a8593539b1e16799bcf3a955e7ea`. APK signing verification passed with v3. No Android device was connected for final visual confirmation.

## [v0.7.5] — 2026-11-22

### Android surface orientation correction

- Reverted the v0.7.4 Vulkan `currentTransform` selection after device evidence showed the native game framebuffer rotated while the Android touch overlay remained upright in landscape.
- Restored the earlier working identity-preferred `preTransform` behavior, with `currentTransform` only as the fallback when identity is unsupported.
- Retained the complete `--game-run` package-only APK, Java launcher/game activity, normal/large touch-layout profiles, ADPF changes, MaliSX2 0.5.1, PanVK r10, Display routing, and recent native performance work.
- APK metadata is `versionName=0.7.5-android-port`, `versionCode=705`, size `42,594,860` bytes, SHA-256 `2ef8b49537a43766877f0924d62d6cf247146b0d2c5f7c59373890a265423238`. APK signing and CI verification are required before publication; no Android device was connected for final visual confirmation.

## [v0.7.4] — 2026-11-22

### Complete Android package rebuild

- Rebuilt the release as a package-only game APK with `--game-run`; v0.7.2 and v0.7.3 were accidentally published as the diagnostic NativeActivity probe because that flag was omitted.
- Restored the complete launcher/game Java surface (`LauncherActivity`, `D2RActivity`, `classes.dex`) and both normal/large touch-layout migration profiles from the previously working v0.6.94 build.
- Kept the current Vulkan `currentTransform` fix, ADPF changes, MaliSX2 0.5.1, PanVK r10, Display routing, and recent native performance work.
- APK metadata is `versionName=0.7.4-android-port`, `versionCode=704`, size `42,594,860` bytes, SHA-256 `47eb0f3aee346f8b904cbb02eb7a770f8df679263cfa70c4f702501cdb31481d`. APK signing verification passed with v3. No Android device was connected for final visual confirmation.

## [v0.7.3] — 2026-11-21

### Android display orientation hotfix

- Vulkan swapchains now use the Android surface `currentTransform` for `preTransform`, preventing the presentation engine from rotating an already-upright blit on devices reporting `ROTATE_90`.

- WSL Ubuntu built the generic ARM64 APK successfully; APK metadata is `versionName=0.7.3-android-port`, `versionCode=703`, size `22,883,679` bytes, SHA-256 `a70e57f38eb3abdae9899420d4ee144cee56bf6a8e3d87b0273a05e6261c2315`. APK signing verification passed with v3. No Android device was connected for final visual confirmation.

## [v0.7.2] — 2026-11-20

### Android Vulkan follow-up

- ADPF frame sessions now bind the guest and recording thread IDs together, use `APerformanceHint_setThreads` when available, recreate sessions after thread-group or target changes, and retry failed creation/reporting with bounded backoff.
- Bundled MaliSX2 is pinned to upstream `0.5.1+308fe121c7`; the archive and library SHA-256 values are verified during packaging.
- Android Display-tab routing remains native (`VideoOptionsPanel`); the focused regression suite passes.
- WSL Ubuntu built the generic ARM64 APK successfully; APK metadata is `versionName=0.7.2-android-port`, `versionCode=702`, size `22,883,679` bytes, SHA-256 `7ed7453adbf6bf03b0920c201991171ff45b0ec4555d7e381deb740c1cfe8758`. APK signing verification passed with v3. No Android device was connected, so device A/B and runtime Display-tab visibility remain pending.

## [v0.7.1] — 2026-11-20

### Android Vulkan performance

- Replaced per-operation `calloc`/`free` churn for deferred `post_op` metadata with a queue-serialized freelist backed by 64-entry chunks. GPU resources still retire at their real fence, FIFO guest-memory publication is unchanged, and the chunks are released during async shutdown.
- Expanded the conservative async-copy page Bloom filters from 512 to 8,192 bits and the representable per-range limit from 512 KiB to 8 MiB. The saved frame-1080 log reported 9,305.67 checks/frame and 9,304.67 exact FIFO-chain scans/frame before this change.
- Bloom-filter negatives only reject impossible overlap. Every possible hit, overflow, and range larger than 8 MiB still uses the original exact FIFO scan.

### Verification and artifact

- Commit: [`4f0933a`](https://github.com/rufl/POORD2ROID/commit/4f0933a4abe6fc461d9e8722809e0401fa8c457a).
- ARM64 game-host and release APK build completed successfully.
- APK metadata: `versionName=0.7.1-android-port`, `versionCode=701`.
- Artifact: [`D2R-Android-port-v0.7.1-4f0933a.apk`](https://github.com/rufl/POORD2ROID/releases/download/v0.7.1/D2R-Android-port-v0.7.1-4f0933a.apk), 28,700,056 bytes.
- SHA-256: `fdc82bd5a33e9f081bf04c4cb8073358a50b9ebec5f48b85c0227323730c6312`.
- No Android device was attached for a matched A/B run. This release makes no measured FPS claim.

## [v0.7.0] — 2026-11-19

- Recover from `APerformanceHintSession_report` failures by closing the failed session and permitting recreation with the existing 60→3,600-cycle backoff.
- Retry ADPF session creation indefinitely rather than disabling it after three transient failures.
- Validate acquire/present cycles across the guest and recording threads using the window and wall clock; repeated acquire keeps the earliest start.

## [v0.6.99] — 2026-11-19

- Retry ADPF hint-session creation indefinitely with bounded backoff.
- Preserve the earliest repeated acquire and use the acquire index only for correlation.

## [v0.6.98] — 2026-11-19

- Fix ADPF cycles being rejected solely because acquire and present run on different threads.
- Keep the earliest acquire timestamp within a frame.

[v0.8.0]: https://github.com/rufl/POORD2ROID/releases/tag/v0.8.0
[v0.7.5]: https://github.com/rufl/POORD2ROID/releases/tag/v0.7.5
[v0.7.9.1]: https://github.com/rufl/POORD2ROID/releases/tag/v0.7.9.1
[v0.7.9]: https://github.com/rufl/POORD2ROID/releases/tag/v0.7.9
[v0.7.8]: https://github.com/rufl/POORD2ROID/releases/tag/v0.7.8
[v0.7.7]: https://github.com/rufl/POORD2ROID/releases/tag/v0.7.7
[v0.7.6]: https://github.com/rufl/POORD2ROID/releases/tag/v0.7.6
[v0.7.4]: https://github.com/rufl/POORD2ROID/releases/tag/v0.7.4
[v0.7.2]: https://github.com/rufl/POORD2ROID/releases/tag/v0.7.2
[v0.7.1]: https://github.com/rufl/POORD2ROID/releases/tag/v0.7.1
[v0.7.0]: https://github.com/rufl/POORD2ROID/releases/tag/v0.7.0
[v0.6.99]: https://github.com/rufl/POORD2ROID/releases/tag/v0.6.99
[v0.6.98]: https://github.com/rufl/POORD2ROID/releases/tag/v0.6.98
