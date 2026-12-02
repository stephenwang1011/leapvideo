# leapvideo

**四目视界 · Android 本地四目鱼眼录像播放器**

LeapVideo 用于观看包含前、后、左、右四路画面的本地录像，支持鱼眼校正、四路总览、单目查看，以及行车录像和哨兵录像目录浏览。适配 Android 手机和平板，也可安装到满足运行条件的 Android 车机。

当前版本：**1.6.0** · 最低系统：**Android 8.0 / API 26**

**下载安装：** [GitHub Releases 最新版本](https://github.com/stephenwang1011/leapvideo/releases/latest) → Assets → `LeapVideo-版本号-release.apk`。

## 功能

- **本地播放**：支持 `.mp4` 和 Annex-B 格式的 `.h264`、`.264`、`.avc` 裸码流。
- **四路同步**：从同一视频帧提取四个镜头，支持四目总览和单目放大。
- **鱼眼校正**：支持等距、等立体角镜头模型，提供平面透视和 Panini 构图。
- **交互取景**：单目校正模式支持拖动视角、双指缩放；可调视场角、光心、半径和旋转。
- **原画对比**：可随时切换原始鱼眼与校正画面。
- **原始细节优先**：默认直接从解码纹理采样，四目总览保持 1:1 原始校正，单目放大时叠加受邻域极值严格限制的无光晕锐化（可在参数面板调整强度或设为 0% 关闭），绕过时域混合与 AI 缩小。
- **倍速播放**：支持 `0.5x`、`0.75x`、`1x`、`1.25x`、`1.5x`、`2.0x` 六档倍速，竖屏在进度条右侧、横屏在右侧工具栏切换，设置自动记忆。
- **可选画质处理**：提供方向自适应采样、锐化、对比度调节及暂停 AI 增强。
- **录像库**：识别 `driverecord` 和 `sentinel`，支持日期分组、筛选及系统目录授权。
- **横竖屏布局**：横屏使用右侧操作栏，竖屏使用顶部和底部操作区。
- **状态保存**：保存最近导入的视频副本、播放位置和镜头参数。

应用不申请联网权限，视频处理在设备本地完成。

## 视频布局

输入视频应为 **2×2 拼接的四目画面**，方向对应如下：

| 左列 | 右列 |
| --- | --- |
| 前方 | 后方 |
| 左侧 | 右侧 |

开发样例为 1920×1536、25 fps，每路为 960×768。应用不是自动识别任意多摄像头布局的通用播放器。

裸 H.264 通过 mp4parser 无损封装为 MP4 后播放，不重新编码。裸流帧率可在参数面板设置，下次导入时生效；MP4 中已有的音轨可随视频播放。

## 使用

1. 安装自行构建的 APK，打开应用。
2. 点击加号进入录像库，选择“打开单个视频”，或通过“连接录像 U 盘”授权录像目录。
3. 点击任意一路画面或方向按钮进入单目；点击总览按钮、双击单目画面或按返回键回到总览。
4. 在“校正”模式下拖动、缩放取景；点击扳手进入“校正参数”。

建议日常保留 **“原始细节优先”**。需要试用 AI 时，关闭该选项，再开启“高清画面采样”和“暂停 AI 画质增强”。暂停后按当前取景逐路处理，完成时显示“AI 增强”；继续播放回到实时显示路径。

目录授权通过 Android 系统文件选择器完成。录像库扫描只读取元数据，点选后才导入播放，不移动或重命名源录像。实体车机的 U 盘挂载路径、系统选择器和访问权限仍需按车型验证。

## 画质说明

鱼眼校正会重新分配并拉伸源像素，放大不会增加原片记录的真实细节。默认镜头参数为估算初值，并非实测标定；Panini 可减轻边缘拉伸，但部分横线可能弯曲。

AI 增强使用 Real-ESRGAN，可改善部分轮廓的显示观感，也可能平滑或重绘纹理、文字，不能将输出当作恢复出的真实车牌信息。它用于暂停查看，不保证实时 AI 播放或所有设备上的相同效果。需要 OpenGL ES 3 和浮点渲染目标支持；不支持时保留基础播放。

导入较大裸码流时需要为临时副本和封装结果预留空间。约 160 MB 的样例建议至少预留 500 MB。

## 构建

环境要求：

- JDK 17
- Android SDK Platform 35、Build Tools 35.0.0
- 配置 `JAVA_HOME` 和 `ANDROID_HOME`

Windows PowerShell 构建签名 Release：

```powershell
./tools/build.ps1
```

输出：`dist/LeapVideo-1.6.0-release.apk`。

脚本首次运行会在 `.local/` 生成本地签名配置。后续覆盖升级应使用同一签名。签名文件、构建缓存和本地 APK 不纳入 Git。

调试构建与静态检查：

```powershell
./gradlew.bat assembleDebug
./gradlew.bat lintRelease
```

调试包使用 `com.leapvideo.player.debug`，可与正式包并存。Gradle 首次构建需要下载依赖。

## GitHub Actions 自动发布

[Build and publish APK](https://github.com/stephenwang1011/leapvideo/actions/workflows/release.yml) 会安装 JDK 17 和 Android SDK 35，执行 Release 构建、Lint、签名校验，生成 APK 与 `SHA256SUMS.txt`，上传至 GitHub Release。Actions 页面也保留 30 天构建产物。

发布前在 `app/build.gradle` 更新 `versionCode` 和 `versionName`，提交并推送，然后创建对应版本标签：

```bash
git tag v1.5.2
git push origin v1.5.2
```

标签必须等于 `v` 加 APK 的 `versionName`。也可在 Actions 页面选择 **Run workflow** 手动构建并发布当前版本。已有 Release 不会被覆盖；修订发布请递增版本。手动运行遇到已有同名标签时，要求其指向当前构建提交。

仓库的 **Settings → Secrets and variables → Actions** 需要配置以下签名 Secrets（Fork 或迁移仓库时需重新配置）：

| Secret | 内容 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | `.local/release.jks` 文件的 Base64 编码 |
| `ANDROID_SIGNING_PROPERTIES_BASE64` | `.local/signing.properties` 文件的 Base64 编码，其中 `storeFile=.local/release.jks` |

两个文件必须来自同一套签名配置，才能与已有安装包覆盖升级。工作流使用自动提供的 `GITHUB_TOKEN` 创建 Release，无需额外发布 Token。

## 代码结构

```text
app/src/main/java/com/leapvideo/player/
  MainActivity.java       界面、播放控制、生命周期与设置
  FisheyeView.java        鱼眼投影、手势与 GPU 渲染
  Lens.java               镜头参数与取景预设
  FrameCache.java         可选解码帧缓存与时域处理
  DetailPass.java         可选细节后处理
  NeuralDetail.java       暂停 AI 增强的 GPU 推理
  MultiFrameEnhancer.java 历史多帧融合实现，当前不自动启用
  VideoImporter.java      本地视频导入
  H264Remuxer.java        H.264 无损封装
  Recording*.java         录像元数据、扫描与录像库
tools/                   构建及验证脚本
verification/            各版本验证报告和数据
experiments/android-ai/  已归档的早期 AI 实验
docs/                    开发迭代记录
```

## 验证

- [直接采样路径与验证边界](verification/sampling/REPORT.md)
- [暂停 AI 增强验证](verification/neural/REPORT.md)
- [录像库验证](verification/library/REPORT.md)
- [开发与迭代记录](docs/DEVELOPMENT_HISTORY.md)

部分验证脚本依赖本地样例、Python 库或专用测试设备。模拟器布局脚本会修改设备尺寸和密度，应先阅读脚本说明；手机截图、源视频和原始设备日志保留在本地，不随源码上传。

## 开源组件

| 组件 | 用途 | 许可 |
| --- | --- | --- |
| mp4parser 1.9.56 | H.264 解析与 MP4 封装 | Apache-2.0 |
| SLF4J Android 1.7.36 | 日志适配 | MIT |
| AMD FidelityFX FSR 1 | EASU / RCAS 算法改写 | MIT |
| Real-ESRGAN | 可选暂停 AI 增强模型 | BSD-3-Clause |

第三方版权和许可见 [assets/licenses](app/src/main/assets/licenses/)。Real-ESRGAN 模型权重已随源码提供；模型转换脚本需要另外准备上游权重和 Python 环境，普通 APK 构建无需重新转换。
