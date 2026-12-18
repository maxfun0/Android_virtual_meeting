# android_virtual_cam（4.56）

基于 Xposed / LSPosed 的虚拟摄像头与虚拟麦克风模块，当前版本 **4.56（versionCode 84）**。  
包名 `com.example.vcam`，compileSdk 31，targetSdk 35，minSdk 21，AGP 7.1.0，Gradle 7.2，JDK 11，NDK/CMake + ShadowHook (`arm64-v8a`)。

## 主要功能

1. **视频素材管理与内置预览**
   - 原样导入 MP4 素材至模块内部 `files/out/virtual.mp4` 并经 `OutProvider` 自动同步至目标应用，不转码、不旋转原视频。
   - 主界面卡片内置预览播放器（播放/暂停/重播、进度拖动、静音切换、分辨率/时长/体积浮标），顶部实时显示模块状态胶囊。
2. **播放与画面设置**
   - **继续上次进度播放**：开启后重开摄像头自动续播，关闭则每次从头播放；单次播放结束停留在尾帧不循环。
   - **传感器伪装横屏**：竖持手机对方看到画面横躺时开启（仅摄像头开启期间生效）。
   - **本地预览反旋转补偿**：竖屏自己预览横躺时开启，采用多视图 LCA 分支隔离与小窗优先策略，自动避开对方共享屏幕。
3. **音频注入与本地监听**
   - 原生 ShadowHook 覆盖 **OpenSL ES**、**AAudio**、**libaudioclient** 与 **Java AudioRecord**，内置 24 抽头 64 相位 Blackman-Sinc 抗混叠重采样与平滑 AGC 限幅。
   - 支持与 **本地监听视频声音** 同时开启（自动适配扬声器 / 耳机路由与 48kHz 立体声转换），关闭摄像头时自动暂停注入与监听并切回真实麦克风。
4. **悬浮控制胶囊与防中断保护**
   - 免悬浮窗权限的可拖动应用内悬浮胶囊（无状态栏通知），实时展示剩余/总时长并提供一键 **「临时关闭 / 恢复」**；关闭视频后保持待机常驻，点击 `×` 手动收起。
   - 视频运行期间保持屏幕常亮并持有 `PARTIAL_WAKE_LOCK`，自动抵抗意外切后台或锁屏导致的采集断连。
5. **无 `.jpg` 标记文件**
   - 所有配置与播放进度均存储于模块私有 `SharedPreferences`，经 `OutProvider` 跨进程同步，不污染系统相册。

## 构建

```bash
./gradlew assembleDebug
```

工程已包含 `.github/workflows/build.yml`，推送至 `main` / `master` 分支即可通过 GitHub Actions 自动拉取 NDK 21.4 与 CMake 3.18.1 编译输出 `app-debug.apk`。
