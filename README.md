# ADB 守护（adbkeeper）

Android TV 开机自动恢复 ADB 调试的小工具。针对重启后固件把 `Settings.Global.adb_enabled` 复位成 0 的电视（如小米 MiTV，Android TV 14）。

纯 Java，零依赖，不用 AndroidX，不用 Gradle：GitHub Actions 里用 `aapt2 → javac → d8 → zipalign → apksigner` 直接出签名 APK，发布到 release `latest`。

## 下载

https://github.com/KrystalQAQ/adbkeeper/releases/download/latest/adbkeeper.apk

## 安装与授权

```sh
adb install -r adbkeeper.apk
adb shell pm grant com.gelab.adbkeeper android.permission.WRITE_SECURE_SETTINGS
# 装完在电视上打开一次应用（解除 stopped 状态，否则收不到开机广播）
adb shell am start -n com.gelab.adbkeeper/.MainActivity
```

测试恢复逻辑：

```sh
adb shell am broadcast -n com.gelab.adbkeeper/.EnsureReceiver
adb logcat -s ADBKeeper
```

## 组件

| 组件 | 作用 |
| --- | --- |
| `BootReceiver` | `BOOT_COMPLETED` 后立即把 `adb_enabled`、`development_settings_enabled` 写为 1，并在 15s / 45s / 120s 复查（JobScheduler 一次性任务 + AlarmManager 双保险） |
| `KeeperJobService` | 周期 15 分钟（`setPersisted(true)`）检查并恢复 |
| `EnsureReceiver` | 导出，action `com.gelab.adbkeeper.action.ENSURE`，收到即执行一次恢复 |
| `MainActivity` | LEANBACK + LAUNCHER 入口，显示状态，「立即恢复」「重新调度守护」 |

## 签名

workflow 依次找：secret `ADBKEEPER_KEYSTORE_B64`（keystore 的 base64）→ 仓库里的 `keystore/adbkeeper.jks` → 都没有就现场生成并作为 artifact `keystore` 上传。密码取 secret `ADBKEEPER_KEYSTORE_PASSWORD`，未设置时为 `adbkeeper`。签名不变才能 `adb install -r` 覆盖升级。
