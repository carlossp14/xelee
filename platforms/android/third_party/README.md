# Third-party files

`openxr_loader_for_android-1.1.63.aar`: the Khronos OpenXR loader for
Android, unchanged from Maven Central
(org.khronos.openxr:openxr_loader_for_android:1.1.63). Apache License 2.0
(https://www.apache.org/licenses/LICENSE-2.0), Copyright The Khronos Group
Inc. and contributors; the AAR carries its own notices.

It is kept here because Maven Central rate-limits GitHub's runners (HTTP
429). tools/build_android.sh points AURORA_OPENXR_ANDROID_AAR at it, and
extern/aurora/cmake/aurora_xr.cmake checks its SHA-256 (622419d2...ded73)
before using it; without it, the build downloads the same file.

To update: change AURORA_OPENXR_ANDROID_VERSION and _SHA256 in
extern/aurora/cmake/AuroraDependencyVersions.cmake, replace this file, and
rename it in tools/build_android.sh.
