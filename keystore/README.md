# Shared signing key

`nyxscan-shared.jks` signs every CI debug build of NyxScan, so each new APK
installs over the one before it on your phone.

It is public on purpose (this repo has no way to store a secret key yet), so it
proves nothing about who built an APK. Only install NyxScan APKs from this
repo's Releases page. To switch to a private key later, add the
`ANDROID_RELEASE_*` secrets and use the release workflow (one uninstall needed).
