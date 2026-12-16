# android_virtual_cam（4.43）

基于 Xposed / LSPosed 的虚拟摄像头与虚拟麦克风模块，当前版本 **4.43（versionCode 71）**。  
包名 `com.example.vcam`，compileSdk 31，targetSdk 35，minSdk 21，AGP 7.1.0，Gradle 7.2，JDK 11，NDK/CMake + ShadowHook (`arm64-v8a`)。

## 主要功能

1. **虚拟摄像头替换（Camera1 / Camera2）**
   - 导入视频一律原样保存，不转码、不旋转、不修改原文件；素材保存在模块内部 `files/out/virtual.mp4`，并通过 `OutProvider` 自动同步至目标应用私有目录。
   - 支持 **「传感器伪装横屏」** 方向修正与本地预览反旋转补偿（`PreviewRotator` + 视图旋转补偿）：竖持手机时对方画面方向正常，本地预览同步适配；开启 **「临时关闭模块」** 或未导入视频时自动失效并复位预览视图，不影响真实摄像头方向。
2. **虚拟麦克风音频注入（Native + Java 四路覆盖）**
   - 集成 ShadowHook Native Hook，覆盖现代会议与 RTC 应用的 **OpenSL ES (`libOpenSLES.so`)**、**AAudio (`libaaudio.so`)**、**Native AudioRecord (`libaudioclient.so`)** 以及 **Java `AudioRecord.read`** 全部重载，支持 `PCM_16BIT` / `PCM_FLOAT` / `PCM_32BIT` / `PCM_8BIT`。
   - 内置 24 抽头 64 相位 Blackman-Sinc 连续多相抗混叠重采样器（`AudioDsp`）、反相防抵消单声道混缩、平滑包络 AGC + 软拐点限幅与 5ms 淡入，解决 44.1k/48kHz 降至 16kHz 时的混叠发闷、帧边界咔嗒声与电平抽吸问题。
   - 会议中支持**实时热切换**虚拟音源与真实麦克风，无需重启目标应用。
3. **音画同步与无缝循环（`MediaSyncClock`）**
   - 引入基于 `SystemClock.elapsedRealtimeNanos()` 的共享单调主时钟：开启麦克风注入时以硬件音频消耗节奏为主时钟（`AV_SYNC_AUDIO_MASTER`），视频逐帧锁步对齐并按循环轮次协同翻页；中途开启麦克风或后开摄像头均可自动双向 seek 对齐。
   - 音频与视频均采用单次 `MediaCodec` 配置 + 片尾 `flush()` 无缝循环，消除重开解码器造成的停顿与累积漂移。
4. **无 `.jpg` 标记文件开关**
   - 所有模块开关均保存在模块私有 `SharedPreferences ("vcam_prefs")`，经 `OutProvider`（`getFlags`）与 `com.example.vcam.CONFIG_CHANGED` 广播实时同步到目标进程。
   - 不再在 `/DCIM/Camera1/` 生成任何 `.jpg` 标记文件，不污染系统相册；首次启动新版时自动迁移旧开关状态并清理历史残留的 `.jpg` 标记文件。

## 使用方法

1. 安装模块并在 **LSPosed** 中启用，作用域勾选目标会议软件（如腾讯会议 `com.tencent.wemeet.app`，保持其子进程勾选）。
2. 在系统应用设置中允许 VCAM 后台运行/关联启动，确保目标进程可随时通过 `OutProvider` 读取开关与素材。
3. 打开 VCAM，点击 **「导入视频」** 选择带音轨的 MP4 素材（点击 **「清除素材」** 可清空已导入文件）。
4. 按需配置开关：
   - **传感器伪装横屏**：竖拿手机对方看到画面横躺时开启（仅模块启用且有素材时生效；临时关闭模块时自动停用，真实摄像头方向不受影响）。
   - **临时关闭模块**：一键直通真实摄像头与真实麦克风，同时自动暂停传感器伪装与预览旋转补偿。
   - **播放视频声音**：通过手机扬声器本地外放视频声音（与麦克风注入互斥）。
   - **关闭提示消息**：屏蔽目标应用内的 Toast 提示。
   - **把视频声音替换进麦克风**：将 `virtual.mp4` 音轨实时注入目标应用麦克风（开启时自动关闭扬声器外放防止回声；关闭后约 1 秒内切回真实麦克风）。
5. 建议在会议软件音频设置中将 AI 强降噪调为「弱」或开启「音乐模式 / 原始声音」，以获得更完整的背景音与人声保真度。

## 构建

```bash
./gradlew assembleDebug
```

工程已包含 `.github/workflows/build.yml`，推送至 `main` / `master` 分支即可通过 GitHub Actions 自动拉取 NDK 21.4 与 CMake 3.18.1 编译输出 `app-debug.apk`（无需打包 ffmpeg）。

## 说明

本项目基于 `w2016561536/android_virtual_cam` 持续演进。旧版手动创建 `.jpg` 控制文件、转码适配与强制横屏流程均已废弃，以上为 4.43 当前流程。
