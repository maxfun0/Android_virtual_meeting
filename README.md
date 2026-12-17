# android_virtual_cam（4.51）

基于 Xposed / LSPosed 的虚拟摄像头与虚拟麦克风模块，当前版本 **4.51（versionCode 79）**。  
包名 `com.example.vcam`，compileSdk 31，targetSdk 35，minSdk 21，AGP 7.1.0，Gradle 7.2，JDK 11，NDK/CMake + ShadowHook (`arm64-v8a`)。

## 主要功能

1. **导入素材与内置视频预览**
   - 导入视频一律原样保存，不转码、不旋转、不修改原文件；素材保存在模块内部 `files/out/virtual.mp4`，并通过 `OutProvider` 自动同步至目标应用私有目录。
   - 导入后可在模块主界面直接**预览播放视频**（支持点击画面或按钮播放/暂停/重播、进度条拖动定位、有声/静音切换，自动保持原始宽高比，离开界面自动暂停）。
2. **自定义开启视频时的播放起点（续播 / 从头播放）**
   - 提供 **「继续上次进度播放」** 开关：关闭（默认）时每次手动重开摄像头从 `00:00` 播放；开启时自动从上次保存的进度续播（导入新视频、清除素材或播完后自动归零）。
3. **单次播放不循环 + 可拖动悬浮窗（含一键临时关闭）**
   - 视频与音频播到片尾自动停留在最后一帧（不循环播放）。
   - 目标应用开启视频时自动显示免悬浮窗权限的可拖动悬浮胶囊（`PlaybackOverlay`，无状态栏通知），实时显示 **剩余时长 / 总时长** 与播完状态，并提供 **「临时关闭 / 恢复」** 一键按钮，会议中无需切回 VCAM 即可即时停用或恢复模块。
4. **防熄屏与后台/意外锁屏抗中断保护**
   - 开启视频时自动保持屏幕常亮（`FLAG_KEEP_SCREEN_ON` + 拦截目标应用清除常亮标志）并持有 `PARTIAL_WAKE_LOCK` 防止 CPU 休眠。
   - 拦截并屏蔽 Android `cameraserver` 在切后台或锁屏时触发的 `CameraDevice.StateCallback.onDisconnected` / `onError`，并在 `ImageReader` 仍有效时保持虚拟帧与音频连续推流；若目标应用因切后台或意外锁屏主动关闭采集并随后重开，系统自动识别并从中断处无缝续播（不重置回 `00:00`）。
5. **虚拟摄像头替换与本地外放（Camera1 / Camera2）**
   - 拆分 **「传感器伪装横屏」** 与 **「本地预览反旋转补偿」**（默认关闭）两个独立开关，且均仅在摄像头实际开启时生效：看他人共享屏幕/PPT 时不再误将共享画面逆时针旋转 90° 并放大 1.7 倍；同时追踪全部被旋转过的视图，切换或关闭时完整复位。
   - **本地音频外放与麦克风实时监听**：支持与「把视频声音替换进麦克风」**同时开启**。仅开本地外放时通过 `LocalSoundPlayer` 播放；与麦克风注入同时开启时，由 `AudioInjector` 内置的非阻塞 `AudioTrack` 直接镜像播放正在注入麦克风的精确 PCM 音频（通话模式下自动使用 `USAGE_VOICE_COMMUNICATION` 随听筒/扬声器/耳机路由，避免被会议 VoIP 音频焦点静音），实现零漂移、无回声的本地监听。
6. **虚拟麦克风音频注入（Native + Java 四路覆盖）**
   - 集成 ShadowHook Native Hook，覆盖 **OpenSL ES (`libOpenSLES.so`)**、**AAudio (`libaaudio.so`)**、**Native AudioRecord (`libaudioclient.so`)** 与 **Java `AudioRecord.read`** 全部重载，内置 24 抽头 64 相位 Blackman-Sinc 连续多相抗混叠重采样器、平滑包络 AGC + 软拐点限幅与 5ms 淡入，支持会议中实时热切换虚拟音源与真实麦克风。
7. **无 `.jpg` 标记文件开关**
   - 所有开关与进度均存储在模块私有 `SharedPreferences ("vcam_prefs")`，经 `OutProvider` 与广播跨进程同步，不污染系统相册。

## 构建

```bash
./gradlew assembleDebug
```

工程已包含 `.github/workflows/build.yml`，推送至 `main` / `master` 分支即可通过 GitHub Actions 自动拉取 NDK 21.4 与 CMake 3.18.1 编译输出 `app-debug.apk`。
