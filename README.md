# DoLook

DoLook (你做我看) 是一款运动辅助软件，他能监控你的运动过程，指出动作不到位的地方。

## 姿态识别 (Pose Landmarker)

App 使用 **CameraX** 采集摄像头帧，交给 **MediaPipe Pose Landmarker** 做端上实时推理， 并把检测到的 33
个人体关键点绘制在预览画面之上。

### 架构

| 文件                           | 职责                                                                                                      |
|--------------------------------|-----------------------------------------------------------------------------------------------------------|
| `pose/PoseLandmarkerHelper.kt` | 封装 MediaPipe `PoseLandmarker`（LIVE_STREAM 模式）：把 CameraX 的 `ImageProxy` 转成 `MPImage` 并异步推理 |
| `ui/CameraScreen.kt`           | 相机权限、CameraX `Preview` + `ImageAnalysis` 绑定、Compose UI 与状态栏                                   |
| `ui/PoseOverlayView.kt`        | 自定义 `View`，按 FILL_CENTER 规则把归一化关键点映射到屏幕并绘制骨架                                      |

### 数据流

```
CameraX ImageAnalysis (RGBA_8888, 640x480)
        │  analysisExecutor (单线程)
        ▼
PoseLandmarkerHelper.detectLiveStream()   // 旋转 / 镜像 → Bitmap → MPImage
        │  PoseLandmarker.detectAsync()
        ▼
LandmarkerListener.onResults()            // 切回主线程
        │
        ▼
PoseOverlayView.setResults()              // 绘制关键点与骨架
```

### 关键配置

- `ImageAnalysis`：`STRATEGY_KEEP_ONLY_LATEST` 背压 + `OUTPUT_IMAGE_FORMAT_RGBA_8888`（MediaPipe 要求）。
- 模型：默认 `pose_landmarker_full.task`（更精准）。可在
  `PoseLandmarkerHelper` 的 `modelAssetPath` 中切换为 `lite` / `heavy`。
- 摄像头：底部按钮可在前后摄像头间切换；切前置时对输入做水平镜像，使关键点坐标与预览保持一致。

### 推理加速与线程模型

- **delegate**：默认优先启用 GPU（`Delegate.GPU`），设备不支持或初始化失败时自动回退到 CPU； 当前生效的
  delegate 会显示在状态栏（`开合跳 · 0 次 · 后置 · GPU`）。
- **线程约束**：MediaPipe 的 Task（尤其 GPU delegate 的 EGL 上下文）必须在创建它的线程上使用， 因此
  `PoseLandmarkerHelper` 的构造、`detectLiveStream()` 与 `clear()` 统一在 CameraX 的 单线程 analyzer
  executor 上执行（见 `CameraScreen.kt`）。
- **回退逻辑**：`PoseLandmarkerHelper.setupPoseLandmarker()` 按「首选 delegate → CPU」顺序尝试，
  任一成功即停止，两者都失败才通过 `onError` 上报。

### 模型下载

模型未纳入版本控制之外的分发流程时，可用以下命令重新获取：

```bash
# full（默认，约 9 MB）
curl -L -o app/src/main/assets/pose_landmarker_full.task \
  https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/1/pose_landmarker_full.task

# lite（更快，约 5.5 MB）
curl -L -o app/src/main/assets/pose_landmarker_lite.task \
  https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_lite/float16/1/pose_landmarker_lite.task
```

## 原始视频录制

训练页底部新增红色录制键：把 CameraX 采集到的原始相机画面录成 MP4（**不含**叠加的骨架），
并保存到系统相册的 `Movies/DoLook/` 目录。

### 行为与取舍

- **只录原始画面**：`VideoCapture` 与 `Preview` / `ImageAnalysis` 并排绑定，骨架绘制在 Compose /
  `Canvas` 层，因此视频里只有真实画面，方便回看动作或用于离线分析。
- **无音频、无额外权限**：不调用 `withAudioEnabled()`，因此不需要 `RECORD_AUDIO`；Android 10+
  通过 MediaStore 写入相册，也不需要存储权限。
- **三路流回退**：部分设备无法同时提供「预览 + 推理 + 录制」三路流时，自动退化为「预览 + 推理」，
  录制按钮置灰并给出提示，姿态识别不受影响。
- **录制限制**：录制期间禁用镜头切换，避免中途更换摄像头导致文件损坏；退出训练会先停止录制，
  文件由 CameraX 完成收尾后写入相册。
- **文件命名**：`DoLook_yyyyMMdd_HHmmss.mp4`，时长上限与画质由 CameraX `Recorder` 决定
  （优先 FHD，不支持时自动降低）。

### 代码位置

| 文件 | 职责 |
|------|------|
| `video/RawVideoRecorder.kt` | 封装 CameraX `VideoCapture`：MediaStore 输出、开始/停止、错误映射 |
| `ui/CameraScreen.kt` | 绑定录制用例、录制按钮、录制计时与保存提示 |

### 手动验证

1. 进入训练页，点击底部红色录制键，右上角出现 `● REC mm:ss` 计时；
2. 点击停止（红色圆点变为圆角方块），底部提示「原始视频已保存至相册 Movies/DoLook」；
3. 在系统相册/文件管理器的 `Movies/DoLook/` 下可播放该视频，且画面中没有骨架叠加。

## 动作检测

基于 Pose Landmarker 的 33 个关键点，实时识别动作并计数。训练页顶部可切换
「开合跳 / 波比跳」，切换后检测器与计数自动重置。

### 开合跳

#### 判定方法

| 特征                  | 计算                           | 说明                                       |
|-----------------------|--------------------------------|--------------------------------------------|
| 腿张开比例 `legRatio` | 双脚踝水平间距 / 肩宽          | 用水平间距而非欧氏距离，消除画面宽高比影响 |
| 双手上举              | 双腕 y 是否高于同侧肩膀 / 鼻尖 | 判断手臂是否举起                           |

状态机：`UNKNOWN/CLOSED → OPEN → CLOSED`，每完成一次「收拢 → 展开 → 收拢」计数 +1。 采用「连续稳定帧（默认
3）+ 最小相位间隔（默认 200ms）」防抖，避免关键点抖动造成误计数。

### 波比跳

#### 判定方法

| 特征                        | 计算                                    | 说明                                     |
|-----------------------------|-----------------------------------------|------------------------------------------|
| 屈腿比例 `legFoldRatio`     | (踝中点 y − 髋中点 y) / 肩宽            | 直立时最大，下蹲/平板时明显缩小          |
| 躯干比例 `torsoRatio`       | (髋中点 y − 肩中点 y) / 肩宽            | 直立时为正，躯干接近水平时趋近 0         |
| 双手撑地 `handsOnFloor`     | 双腕 y 是否低于同侧膝盖，且身体处于低位 | 把波比跳与普通深蹲区分开                 |

状态机：`UNKNOWN/STANDING → LOW → (PLANK) → STANDING`。只有低位阶段稳定出现过
「双手撑地」，再回到直立姿势时才计数 +1，因此单纯深蹲或只弯腰碰膝都不会误计数。
同样使用「连续稳定帧（默认 3）+ 最小相位间隔（默认 250ms）」防抖。

### 代码位置

| 文件                                          | 职责                                                  |
|-----------------------------------------------|-------------------------------------------------------|
| `pose/exercise/ExerciseDetector.kt`           | 通用 `ExerciseDetector` / `ExerciseState` 契约        |
| `pose/exercise/ExerciseKind.kt`               | 可训练动作清单，按枚举创建对应检测器                  |
| `pose/exercise/JumpingJackDetector.kt`        | 开合跳实现（纯逻辑状态机，无 Android 依赖）           |
| `pose/exercise/BurpeeDetector.kt`             | 波比跳实现（纯逻辑状态机，无 Android 依赖）           |
| `pose/PosePoint.kt` / `pose/PoseLandmarks.kt` | 与 MediaPipe 解耦的关键点模型与索引                   |
| `app/src/test/.../JumpingJackDetectorTest.kt` | 开合跳的 9 个单元测试（含接口契约）                   |
| `app/src/test/.../BurpeeDetectorTest.kt`      | 波比跳的 11 个单元测试（相位、计数、防抖、重置）      |

### 扩展新动作

相机与 UI 层只依赖通用接口：

```kotlin
interface ExerciseDetector {
    val name: String
    val repetitionCount: Int
    fun update(points: List<PosePoint>, timestampMs: Long): ExerciseState
    fun reset()
}
```

新增动作（例如深蹲）只需：

1. 实现 `ExerciseDetector`，在 `update()` 中返回自定义的 `ExerciseState` 实现；
2. 在 `ExerciseKind` 中登记名称并实现 `createDetector()`。

训练页的动作下拉菜单会自动列出新动作，`CameraScreen` 无需改动。动作特有的量化指标可通过
`ExerciseState.detail` 以文本形式补充展示。

### 可调参数

- `JumpingJackDetector`：`openLegRatio`(1.3)、`closeLegRatio`(0.8)、`minVisibility`(0.5)、
  `stableFrames`(3)、`minPhaseDurationMs`(200)。
- `BurpeeDetector`：`standingTorsoRatio`(0.65)、`standingLegRatio`(1.15)、`lowLegRatio`(1.0)、
  `plankTorsoRatio`(0.45)、`handKneeMarginRatio`(0.10)、`minVisibility`(0.5)、
  `stableFrames`(3)、`minPhaseDurationMs`(250)。

> 两种方法都假设人物正面朝向相机。侧身时肩宽测量不可靠，会暂停判定并提示「请让全身进入画面」。

## 动作评分

在计数之上，每完成一次动作给出 0–100 的动作质量分，训练页实时显示
「本次得分 · 等级 · 本次训练均分」。

### 评分时机

评分看的是「这一次动作做到最好的那一帧」，而不是结束帧：检测器每帧把动作质量（0…1）
交给 `RepScorer`，只保留本次重复内的最高质量；动作完成并计数时换算成 0–100 分并归档。
未达成的动作（如只下蹲、没撑地的波比跳）整次丢弃，不进入评分序列。这样关键点抖动
不会拉低得分，评分也只产生在完整动作上。

### 评分维度

| 动作 | 维度（权重） | 说明 |
|------|--------------|------|
| 开合跳 | 幅度 50% / 手臂 35% / 对称 15% | 幅度以 `openLegRatio × 1.25` 为目标，越接近满分越高；手臂过顶满分、仅过肩得部分分；左右脚踝/手腕高度差越小越对称 |
| 波比跳 | 平板 50% / 下蹲深度 25% / 撑地 15% / 对称 10% | 躯干接近水平且双手撑地是完整波比跳的关键，权重最高；深度按下蹲阈值归一化；左右手腕高度差衡量双手是否同步 |

各维度权重之和为 1，动作做满时即 100 分。

### 等级

| 分数 | 等级 |
|------|------|
| 90–100 | 优秀 |
| 75–89 | 良好 |
| 60–74 | 及格 |
| 0–59 | 待改进 |

等级只用于 UI 的文案与配色，底层分数始终保留，便于看出进步幅度。

### 代码位置

| 文件 | 职责 |
|------|------|
| `pose/exercise/ExerciseScore.kt` | `ScoreGrade` 等级映射、`ScoreSummary` 汇总、`RepScorer` 单次训练评分器 |
| `pose/exercise/JumpingJackDetector.kt` | 开合跳的动作质量计算（幅度/手臂/对称） |
| `pose/exercise/BurpeeDetector.kt` | 波比跳的动作质量计算（平板/深度/撑地/对称） |
| `ui/CameraScreen.kt` | `StatusCard` 内 `ScoreReadout`：本次得分、等级与均分 |
| `app/src/test/.../ExerciseScoreTest.kt` | 评分器与等级阈值的单元测试 |

### 扩展新动作

实现 `ExerciseDetector` 时接入评分只需三步：

1. 在 `update()` 中每帧调用 `scorer.sample(quality)`，`quality` 取值 0…1；
2. 在计数 `repetitionCount++` 的同一处调用 `scorer.finishRepetition()`；
   未达成的动作调用 `scorer.discardCurrentRepetition()`；
3. 状态对象里用 `override val score: ScoreSummary? = scorer.summary()` 暴露汇总。

`CameraScreen` 只读取 `ExerciseState.score`，新增动作无需改动 UI。

### 可调参数

- `ScoreGrade`：`FAIR_MIN`(60)、`GOOD_MIN`(75)、`EXCELLENT_MIN`(90)。
- `JumpingJackDetector`：`OPEN_RATIO_TARGET_FACTOR`(1.25)、`PARTIAL_ARM_CREDIT`(0.55)、
  权重 `WEIGHT_OPENNESS`(0.50) / `WEIGHT_ARMS`(0.35) / `WEIGHT_SYMMETRY`(0.15)。
- `BurpeeDetector`：权重 `WEIGHT_PLANK`(0.50) / `WEIGHT_DEPTH`(0.25) / `WEIGHT_HANDS`(0.15) /
  `WEIGHT_SYMMETRY`(0.10)。

### 运行

需要一台带摄像头的真机（模拟器无法提供有效相机帧）：

```bash
./gradlew :app:installDebug
```
