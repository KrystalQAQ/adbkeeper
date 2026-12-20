# ADB 守护（adbkeeper）

Android TV 开机自动恢复 ADB 调试的小工具。针对重启后固件把 `Settings.Global.adb_enabled` 复位成 0 的电视（如小米 MiTV，Android TV 14）。

纯 Java，零依赖，不用 AndroidX，不用 Gradle：GitHub Actions 里用 `aapt2 → javac → d8 → zipalign → apksigner` 直接出签名 APK，发布到 release `latest`。

## 下载

https://github.com/KrystalQAQ/adbkeeper/releases/download/latest/adbkeeper.apk

## 安装与授权

```sh
adb install -r adbkeeper.apk
adb shell pm grant com.gelab.adbkeeper android.permission.WRITE_SECURE_SETTINGS
adb shell cmd notification allow_listener com.gelab.adbkeeper/com.gelab.adbkeeper.RevivalListener
# 开启无障碍兜底服务（组件名也可在电视设置的无障碍列表中看到）
adb shell settings put secure enabled_accessibility_services com.gelab.adbkeeper/com.gelab.adbkeeper.KeeperA11yService
adb shell settings put secure accessibility_enabled 1
```

测试恢复逻辑：

```sh
adb shell am broadcast -n com.gelab.adbkeeper/.EnsureReceiver
adb logcat -s ADBKeeper
```

## 组件

| 组件 | 作用 |
| --- | --- |
| `BootReceiver` | 收到 `BOOT_COMPLETED`、小米 `STARTAPPS_PRIORITY_NORMAL`、Quick Boot 等广播后恢复设置，安排 15s / 45s / 120s 及每 60s 共 10 次复查 |
| `KeeperA11yService` | 组件 `com.gelab.adbkeeper/.KeeperA11yService`；系统绑定后立即恢复并调度守护，亮屏唤醒时立即恢复并链式复查 20 分钟，熄屏后取消；也监听 `adb_enabled` 变化 |
| `RevivalListener` | 组件 `com.gelab.adbkeeper/.RevivalListener`；系统重绑通知监听后，追加并恢复无障碍服务、检查 ADB、重设周期任务，并监听屏幕唤醒 |
| `KeeperJobService` | 周期 15 分钟（`setPersisted(true)`）检查并恢复 |
| `EnsureReceiver` | 导出，action `com.gelab.adbkeeper.action.ENSURE`，收到即执行一次恢复 |
| `MainActivity` | LEANBACK + LAUNCHER 入口，显示状态，「立即恢复」「重新调度守护」 |

## 签名

workflow 依次找：secret `ADBKEEPER_KEYSTORE_B64`（keystore 的 base64）→ 仓库里的 `keystore/adbkeeper.jks` → 都没有就现场生成并作为 artifact `keystore` 上传。密码取 secret `ADBKEEPER_KEYSTORE_PASSWORD`，未设置时为 `adbkeeper`。签名不变才能 `adb install -r` 覆盖升级。
