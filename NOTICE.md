# Notice

**Villan Player** is based on **Krypton Player** by RoxyBasicNeedBot
(https://github.com/RoxyBasicNeedBot/Krypton-Player), licensed under the
GNU Affero General Public License v3.0 (see `LICENSE`). The full upstream
git history is kept in this repository.

Changes made here:
- Upstream publishing workflows (Telegram, Play Store, Snap, release and README bots)
  only run in the upstream repository; they stay in place but do nothing here.
- Added `.github/workflows/build-apk.yml`, which builds the APKs and uploads them
  as a workflow artifact.
- Rebranded as Villan Player: app name, logo, package id `com.villan.player`,
  community links (t.me/VillanCommunity) and the in-app update source
  (Ownermood/Player releases). The About screen keeps a credit line to Krypton Player.

Anyone who distributes an APK built from this repository must offer its
complete corresponding source code under the AGPL-3.0.
