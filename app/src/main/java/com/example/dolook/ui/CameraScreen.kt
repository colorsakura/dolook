package com.example.dolook.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.dolook.pose.PoseLandmarkerHelper
import com.example.dolook.pose.PosePoint
import com.example.dolook.pose.exercise.EmptyExerciseState
import com.example.dolook.pose.exercise.ExerciseDetector
import com.example.dolook.pose.exercise.ExerciseKind
import com.example.dolook.pose.exercise.ExerciseState
import com.example.dolook.pose.exercise.ScoreGrade
import com.example.dolook.pose.exercise.ScoreSummary
import com.example.dolook.ui.components.pressScale
import com.example.dolook.ui.theme.CameraScrim
import com.example.dolook.ui.theme.CameraScrimSoft
import com.example.dolook.ui.theme.DoLookMotion
import com.example.dolook.ui.theme.LocalReducedMotion
import com.example.dolook.video.RawVideoRecorder
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.delay
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** 一帧推理结果及其输入尺寸，用于驱动叠加层绘制。 */
private data class PoseFrame(
    val result: PoseLandmarkerResult,
    val imageWidth: Int,
    val imageHeight: Int,
    val inferenceTimeMs: Long,
)

/** 录制流程的 UI 阶段，用于切换按钮形态与录制指示。 */
private enum class RecordPhase { Idle, Starting, Recording, Saving }

/** 一次性的录制结果提示（保存成功或失败），短暂显示后自动消失。 */
private data class VideoNotice(val text: String, val isError: Boolean)

/** 录制红：与 iOS 相机录制键接近的高饱和红，在深色画面上依然醒目。 */
private val RecordRed = Color(0xFFFF453A)

private const val CAMERA_TAG = "CameraScreen"

@Composable
fun CameraScreen(
    onExit: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current

    // 运动辅助需要持续观察画面，避免系统无操作后自动息屏。
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted -> hasCameraPermission = granted }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (hasCameraPermission) {
            PoseCameraContent(onExit = onExit)
        } else {
            PermissionRequest(
                onRequest = { permissionLauncher.launch(Manifest.permission.CAMERA) },
            )
        }
    }
}

@Composable
private fun PoseCameraContent(onExit: () -> Unit) {
    val context = LocalContext.current
    // MainActivity 本身即 LifecycleOwner，直接复用可避免额外依赖。
    val lifecycleOwner = context as LifecycleOwner

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }

    var frame by remember { mutableStateOf<PoseFrame?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var lensFacing by remember { mutableStateOf(CameraSelector.LENS_FACING_BACK) }

    // 以通用接口持有检测器，后续接入新动作时只需扩展 ExerciseKind。
    // 用名称做 rememberSaveable，切换动作后即使进程重建也能恢复选择。
    var exerciseName by rememberSaveable { mutableStateOf(ExerciseKind.DEFAULT.name) }
    val exerciseKind = ExerciseKind.fromName(exerciseName)
    val detector: ExerciseDetector = remember(exerciseKind) { exerciseKind.createDetector() }
    val currentDetector by rememberUpdatedState(detector)
    var exerciseState by remember { mutableStateOf<ExerciseState>(EmptyExerciseState) }

    // 切换动作时清空当前计数与提示，新检测器本身从零开始。
    LaunchedEffect(exerciseKind) {
        exerciseState = EmptyExerciseState
    }

    // GPU delegate 要求 Task 在创建它的线程上使用，因此把 helper 的构造也放到
    // analyzer executor 上，与 detectLiveStream() 保持同一线程。
    var helper by remember { mutableStateOf<PoseLandmarkerHelper?>(null) }

    LaunchedEffect(Unit) {
        helper = analysisExecutor.runAsync {
            PoseLandmarkerHelper(
                context = context.applicationContext,
                modelAssetPath = PoseLandmarkerHelper.MODEL_POSE_LANDMARKER_FULL,
                listener = object : PoseLandmarkerHelper.LandmarkerListener {
                    override fun onResults(
                        result: PoseLandmarkerResult,
                        inputWidth: Int,
                        inputHeight: Int,
                        inferenceTimeMs: Long,
                    ) {
                        mainExecutor.execute {
                            frame = PoseFrame(result, inputWidth, inputHeight, inferenceTimeMs)
                            val landmarks = result.landmarks().firstOrNull()
                            val points = landmarks?.map {
                                PosePoint(it.x(), it.y(), it.visibility().orElse(1f))
                            }
                            exerciseState = currentDetector.update(
                                points = points ?: emptyList(),
                                timestampMs = System.currentTimeMillis(),
                            )
                        }
                    }

                    override fun onError(message: String) {
                        mainExecutor.execute { errorMessage = message }
                    }
                },
            )
        }
    }

    // 录制与姿态识别共用同一台相机：VideoCapture 录制相机的原始输出（不含骨架叠加），
    // 与 Preview / ImageAnalysis 一起绑定；少数设备无法同时提供三路流时会自动退化。
    val videoCapture = remember {
        VideoCapture.withOutput(
            Recorder.Builder()
                .setQualitySelector(
                    QualitySelector.from(
                        Quality.FHD,
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
                    ),
                )
                .build(),
        )
    }
    val videoRecorder = remember(videoCapture) { RawVideoRecorder(context, videoCapture) }

    // videoCaptureBound 为 false 表示当前设备不支持「边录制边识别」，录制按钮置灰。
    var videoCaptureBound by remember { mutableStateOf(false) }
    var recordPhase by remember { mutableStateOf(RecordPhase.Idle) }
    var recordStartedAtMs by remember { mutableStateOf(0L) }
    var recordElapsedMs by remember { mutableStateOf(0L) }
    var videoNotice by remember { mutableStateOf<VideoNotice?>(null) }

    // 录制计时只驱动 UI，真实时长以 CameraX 结束回调中的 stats 为准。
    LaunchedEffect(recordPhase) {
        if (recordPhase != RecordPhase.Recording) return@LaunchedEffect
        while (true) {
            recordElapsedMs = SystemClock.elapsedRealtime() - recordStartedAtMs
            delay(200L)
        }
    }

    // 保存/失败提示自动消失，不长期占用画面。
    LaunchedEffect(videoNotice) {
        if (videoNotice != null) {
            delay(5_000L)
            videoNotice = null
        }
    }

    fun startRecording() {
        if (!videoCaptureBound || recordPhase != RecordPhase.Idle) return
        recordPhase = RecordPhase.Starting
        val submitted = videoRecorder.start { event ->
            when (event) {
                RawVideoRecorder.Event.Started -> {
                    // 在「准备中」阶段用户可能已点停止，此时不要回退到录制中。
                    if (recordPhase == RecordPhase.Starting) {
                        recordStartedAtMs = SystemClock.elapsedRealtime()
                        recordElapsedMs = 0L
                        recordPhase = RecordPhase.Recording
                    }
                }

                is RawVideoRecorder.Event.Saved -> {
                    recordPhase = RecordPhase.Idle
                    recordElapsedMs = 0L
                    val duration = event.video.durationMs
                    videoNotice = VideoNotice(
                        text = buildString {
                            append("原始视频已保存至相册 ")
                            append(RawVideoRecorder.RELATIVE_PATH)
                            if (duration > 0) append(" · ${formatDuration(duration)}")
                        },
                        isError = false,
                    )
                }

                is RawVideoRecorder.Event.Failed -> {
                    recordPhase = RecordPhase.Idle
                    recordElapsedMs = 0L
                    videoNotice = VideoNotice(event.message, isError = true)
                }
            }
        }
        if (!submitted) recordPhase = RecordPhase.Idle
    }

    fun stopRecording() {
        if (recordPhase != RecordPhase.Recording && recordPhase != RecordPhase.Starting) return
        recordPhase = RecordPhase.Saving
        videoRecorder.stop()
    }

    fun exitTraining() {
        // 先停止录制再退出，让 CameraX 有机会把文件正常收尾写入相册。
        if (recordPhase == RecordPhase.Recording || recordPhase == RecordPhase.Starting) {
            stopRecording()
        }
        onExit()
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            // TextureView 模式，确保 Compose 中叠加的骨架层可见。
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    LaunchedEffect(lifecycleOwner, previewView, lensFacing, helper, videoCapture) {
        // 等 helper 在 analyzer 线程上建好后再绑相机，避免首帧空跑。
        val currentHelper = helper ?: return@LaunchedEffect
        // 切换摄像头时先清空上一路的结果，避免骨架短暂错位。
        frame = null
        videoCaptureBound = false
        runCatching {
            bindCameraUseCases(
                context = context,
                lifecycleOwner = lifecycleOwner,
                previewView = previewView,
                analysisExecutor = analysisExecutor,
                helper = currentHelper,
                lensFacing = lensFacing,
                videoCapture = videoCapture,
            )
        }.onSuccess { videoSupported ->
            videoCaptureBound = videoSupported
            if (!videoSupported) {
                videoNotice = VideoNotice(
                    text = "当前设备不支持同时录制与姿态识别，录制已停用",
                    isError = true,
                )
            }
        }.onFailure { error ->
            errorMessage = "相机启动失败: ${error.message}"
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            // 退出页面时确保录制停止并保存；之后 analyzer 线程才安全释放。
            videoRecorder.stop()
            // clear() 必须与创建/推理同线程；shutdown() 会等待已提交任务完成。
            analysisExecutor.execute { helper?.clear() }
            analysisExecutor.shutdown()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize(),
        )

        AndroidView(
            factory = { PoseOverlayView(it) },
            update = { overlay ->
                val current = frame
                if (current == null) {
                    overlay.clear()
                } else {
                    overlay.setResults(
                        poseLandmarkerResult = current.result,
                        imageWidth = current.imageWidth,
                        imageHeight = current.imageHeight,
                    )
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        StatusCard(
            frame = frame,
            exerciseKind = exerciseKind,
            repetitionCount = exerciseState.repetitionCount,
            exerciseState = exerciseState,
            errorMessage = errorMessage,
            cameraLabel = if (lensFacing == CameraSelector.LENS_FACING_FRONT) "前置" else "后置",
            delegateLabel = helper?.activeDelegate?.let(::delegateLabel) ?: "…",
            recordPhase = recordPhase,
            recordElapsedMs = recordElapsedMs,
            onExerciseSelected = { exerciseName = it.name },
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AnimatedVisibility(
                visible = videoNotice != null,
                enter = fadeIn(DoLookMotion.standard()),
                exit = fadeOut(DoLookMotion.standard()),
            ) {
                videoNotice?.let { VideoNoticePill(it) }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CameraControlButton(
                    icon = Icons.Filled.Close,
                    contentDescription = "退出训练",
                    onClick = ::exitTraining,
                )
                CameraControlButton(
                    icon = Icons.Filled.Refresh,
                    contentDescription = "重置计数",
                    onClick = {
                        detector.reset()
                        exerciseState = EmptyExerciseState
                    },
                )
                RecordButton(
                    phase = recordPhase,
                    enabled = videoCaptureBound,
                    onClick = {
                        if (recordPhase == RecordPhase.Recording ||
                            recordPhase == RecordPhase.Starting
                        ) {
                            stopRecording()
                        } else {
                            startRecording()
                        }
                    },
                )
                CameraControlButton(
                    label = if (lensFacing == CameraSelector.LENS_FACING_FRONT) "后置" else "前置",
                    contentDescription = "切换摄像头",
                    // 录制中切换镜头会中断当前视频，因此只在空闲时允许。
                    enabled = recordPhase == RecordPhase.Idle,
                    onClick = {
                        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                            CameraSelector.LENS_FACING_BACK
                        } else {
                            CameraSelector.LENS_FACING_FRONT
                        }
                    },
                )
            }
        }
    }
}

/**
 * 顶部状态浮层。
 *
 * 用半透明材质而非纯色条：既保证在任意画面上文字可读，又不完全遮挡训练画面。
 * 计数变化时用一次弹起强调「完成一次」这一有意义的时刻，并伴随触觉反馈。
 */
@Composable
private fun StatusCard(
    frame: PoseFrame?,
    exerciseKind: ExerciseKind,
    repetitionCount: Int,
    exerciseState: ExerciseState,
    errorMessage: String?,
    cameraLabel: String,
    delegateLabel: String,
    recordPhase: RecordPhase,
    recordElapsedMs: Long,
    onExerciseSelected: (ExerciseKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduced = LocalReducedMotion.current
    val haptics = LocalHapticFeedback.current
    val countPulse = remember { Animatable(1f) }

    // 因果性 + 节制：只有「完成一次」才触发触觉与弹起，首帧 0 次不触发。
    LaunchedEffect(repetitionCount) {
        if (repetitionCount > 0) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            if (!reduced) {
                countPulse.snapTo(1.22f)
                countPulse.animateTo(1f, DoLookMotion.pop())
            }
        }
    }

    val feedbackColor by animateColorAsState(
        targetValue = if (exerciseState.isActive) {
            Color(0xFF30D158)
        } else {
            Color.White.copy(alpha = 0.9f)
        },
        animationSpec = DoLookMotion.standard(),
        label = "feedbackColor",
    )

    Surface(
        color = CameraScrim,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (errorMessage != null) {
                Text(
                    text = errorMessage,
                    color = Color(0xFFFF453A),
                    style = MaterialTheme.typography.bodySmall,
                )
                return@Column
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ExercisePicker(
                    selected = exerciseKind,
                    onSelected = onExerciseSelected,
                )
                Spacer(modifier = Modifier.weight(1f))
                if (recordPhase != RecordPhase.Idle) {
                    RecordingBadge(phase = recordPhase, elapsedMs = recordElapsedMs)
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(
                    text = "$cameraLabel · $delegateLabel",
                    color = Color.White.copy(alpha = 0.6f),
                    style = MaterialTheme.typography.labelMedium,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(
                        text = repetitionCount.toString(),
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.displaySmall.copy(
                            // 等宽数字，计数跳动时宽度不抖。
                            fontFeatureSettings = "tnum",
                        ),
                        modifier = Modifier.graphicsLayer {
                            scaleX = countPulse.value
                            scaleY = countPulse.value
                        },
                    )
                    Text(
                        text = "次",
                        color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(start = 6.dp, bottom = 4.dp),
                    )
                }
                // 完成动作前不显示评分区域，避免出现无意义的 0 分。
                exerciseState.score?.let { ScoreReadout(it) }
            }

            Text(
                text = exerciseState.feedback,
                color = feedbackColor,
                fontWeight = FontWeight.Medium,
                style = MaterialTheme.typography.bodyMedium,
            )

            val landmarkCount = frame?.result?.landmarks()?.sumOf { it.size } ?: 0
            val detailText = buildString {
                append("关键点: $landmarkCount")
                exerciseState.detail?.let { append(" · $it") }
                frame?.let { append(" · 推理耗时: ${it.inferenceTimeMs} ms") }
            }
            Text(
                text = if (frame == null) "正在等待画面…" else detailText,
                color = Color.White.copy(alpha = 0.6f),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/**
 * 状态卡右侧的动作评分读数：本次得分 + 等级 + 本次训练均分。
 *
 * 分数沿用反馈文字同一套颜色语义（绿=到位、橙=及格、红=待改进），
 * 让「分数」和「实时提示」读起来是同一件事的两个侧面，而不是两套独立语言。
 * 完成第一次动作前整块不渲染，避免用 0 分打击用户。
 */
@Composable
private fun ScoreReadout(
    score: ScoreSummary,
    modifier: Modifier = Modifier,
) {
    val tint by animateColorAsState(
        targetValue = score.lastGrade.tint(),
        animationSpec = DoLookMotion.standard(),
        label = "scoreTint",
    )

    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = buildString {
                append("本次动作 ${score.lastRepScore} 分，${score.lastGrade.label}")
                append("，本次训练均分 ${score.averageScore} 分")
            }
        },
        horizontalAlignment = Alignment.End,
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = score.lastRepScore.toString(),
                color = tint,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.headlineSmall.copy(
                    // 等宽数字，得分变化时宽度不抖。
                    fontFeatureSettings = "tnum",
                ),
            )
            Text(
                text = "分",
                color = tint.copy(alpha = 0.85f),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(start = 2.dp, bottom = 2.dp),
            )
        }
        Text(
            text = "${score.lastGrade.label} · 均分 ${score.averageScore}",
            color = Color.White.copy(alpha = 0.6f),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** 评分等级对应的强调色；绿色与「动作到位」的反馈色保持一致。 */
private fun ScoreGrade.tint(): Color = when (this) {
    ScoreGrade.EXCELLENT -> Color(0xFF30D158)
    ScoreGrade.GOOD -> Color(0xFF64D2FF)
    ScoreGrade.FAIR -> Color(0xFFFF9F0A)
    ScoreGrade.NEEDS_WORK -> Color(0xFFFF453A)
}

/**
 * 状态卡右上角的录制指示：红点 + 时长。
 *
 * 红点做缓慢呼吸（减弱动效时保持静止），强调「正在录制」这一持续状态；
 * 时长使用等宽数字，避免秒数变化时布局抖动。
 */
@Composable
private fun RecordingBadge(phase: RecordPhase, elapsedMs: Long) {
    val reduced = LocalReducedMotion.current
    val transition = rememberInfiniteTransition(label = "recordingDot")
    val pulse by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "recordingDotAlpha",
    )
    val dotAlpha = if (reduced) 1f else pulse

    Surface(
        color = Color.White.copy(alpha = 0.14f),
        shape = RoundedCornerShape(percent = 50),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(RecordRed.copy(alpha = dotAlpha)),
            )
            Text(
                text = when (phase) {
                    RecordPhase.Starting -> "准备中"
                    RecordPhase.Recording -> "REC ${formatDuration(elapsedMs)}"
                    RecordPhase.Saving -> "保存中"
                    RecordPhase.Idle -> ""
                },
                color = Color.White,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFeatureSettings = "tnum",
                ),
            )
        }
    }
}

/** 保存成功 / 失败的短暂提示条，悬在底部控制排上方。 */
@Composable
private fun VideoNoticePill(notice: VideoNotice) {
    val accent = if (notice.isError) RecordRed else Color(0xFF30D158)
    Surface(
        color = Color.Black.copy(alpha = 0.72f),
        shape = RoundedCornerShape(percent = 50),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
            Text(
                text = notice.text,
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/**
 * 录制按钮：白色圆环 + 红色实心圆；录制中变为红色圆角方块（停止）。
 *
 * 与相机原生录制按钮保持一致的肌肉记忆；准备/保存阶段显示进度圈并禁用点击，
 * 避免重复触发。没有可用的录制用例时整体降透明度，但仍保留位置以免布局跳动。
 */
@Composable
private fun RecordButton(
    phase: RecordPhase,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val active = phase == RecordPhase.Recording
    val busy = phase == RecordPhase.Starting || phase == RecordPhase.Saving
    val description = when (phase) {
        RecordPhase.Idle -> "开始录制原始视频"
        RecordPhase.Starting -> "正在启动录制"
        RecordPhase.Recording -> "停止录制原始视频"
        RecordPhase.Saving -> "正在保存视频"
    }

    Box(
        modifier = modifier
            .size(72.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .pressScale(interactionSource = interactionSource, pressedScale = 0.9f)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.35f))
            .border(width = 4.dp, color = Color.White, shape = CircleShape)
            .semantics { contentDescription = description }
            .clickable(
                enabled = enabled && !busy,
                onClickLabel = description,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        when {
            busy -> CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                color = Color.White,
                strokeWidth = 2.dp,
            )

            active -> Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(RecordRed),
            )

            else -> Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(RecordRed),
            )
        }
    }
}

/**
 * 动作选择胶囊。
 *
 * 训练中也能直接切换动作，不必退出重新进入；切换后检测器与计数都会重置。
 * 用下拉菜单而不是循环切换按钮，让「有哪些动作可选」一眼可见。
 */
@Composable
private fun ExercisePicker(
    selected: ExerciseKind,
    onSelected: (ExerciseKind) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val shape = RoundedCornerShape(percent = 50)

    Box {
        Surface(
            color = Color.White.copy(alpha = 0.14f),
            shape = shape,
            modifier = Modifier
                .clip(shape)
                .clickable { expanded = true },
        ) {
            Row(
                modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = selected.label,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleSmall,
                )
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = "切换动作",
                    tint = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            ExerciseKind.entries.forEach { kind ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = kind.label,
                            fontWeight = if (kind == selected) {
                                FontWeight.SemiBold
                            } else {
                                FontWeight.Normal
                            },
                        )
                    },
                    onClick = {
                        expanded = false
                        if (kind != selected) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onSelected(kind)
                        }
                    },
                )
            }
        }
    }
}

/**
 * 相机界面底部的圆形控制按钮。
 *
 * 半透明圆形底衬让按钮在任何画面上都清晰，同时不打断画面；按下即缩放并给出触觉。
 * 切换摄像头按钮直接显示「将切换到的目标」，让操作结果可预期。
 */
@Composable
private fun CameraControlButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    label: String? = null,
    enabled: Boolean = true,
) {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .size(60.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .pressScale(interactionSource = interactionSource, pressedScale = 0.9f)
            .clip(CircleShape)
            .background(CameraScrimSoft)
            .clickable(
                enabled = enabled,
                onClickLabel = contentDescription,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = Color.White,
                modifier = Modifier.size(26.dp),
            )
        } else if (label != null) {
            Text(
                text = label,
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun PermissionRequest(onRequest: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp),
            )
        }
        Text(
            text = "需要相机权限",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(top = 20.dp),
        )
        Text(
            text = "DoLook 需要访问相机才能进行姿态识别，画面仅在设备本地处理。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        Button(
            onClick = onRequest,
            modifier = Modifier
                .padding(top = 24.dp)
                .pressScale(interactionSource = interactionSource),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
            ),
            interactionSource = interactionSource,
        ) {
            Text("授予相机权限")
        }
    }
}

/** 将毫秒格式化为 `mm:ss`；时长超过 99 分钟时分钟数继续累加。 */
private fun formatDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1_000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
}

private fun delegateLabel(delegate: Delegate): String =
    when (delegate) {
        Delegate.GPU -> "GPU"
        Delegate.CPU -> "CPU"
        else -> delegate.name
    }

/** 在指定 [Executor] 上执行 [block] 并挂起等待结果。 */
private suspend fun <T> Executor.runAsync(block: () -> T): T =
    suspendCancellableCoroutine { continuation ->
        execute {
            val result = runCatching(block)
            if (continuation.isActive) {
                result.fold(
                    onSuccess = { continuation.resume(it) },
                    onFailure = { continuation.resumeWithException(it) },
                )
            }
        }
    }

/**
 * 创建并绑定 CameraX 的 [Preview]、[ImageAnalysis] 与录制用例。
 *
 * [ImageAnalysis] 配置为 RGBA_8888 输出（MediaPipe 要求），并采用
 * KEEP_ONLY_LATEST 背压策略以避免帧堆积导致的延迟。
 *
 * @return 是否成功同时绑定录制用例。部分设备无法提供「预览 + 推理 + 录制」三路流，
 *   此时会退化为仅预览与推理，返回 false 由 UI 禁用录制入口。
 */
private suspend fun bindCameraUseCases(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    previewView: PreviewView,
    analysisExecutor: Executor,
    helper: PoseLandmarkerHelper,
    lensFacing: Int,
    videoCapture: VideoCapture<Recorder>,
): Boolean {
    val cameraProvider = context.awaitCameraProvider()

    val cameraSelector = CameraSelector.Builder()
        .requireLensFacing(lensFacing)
        .build()
    val isFrontCamera = lensFacing == CameraSelector.LENS_FACING_FRONT

    val preview = Preview.Builder()
        .build()
        .also { it.surfaceProvider = previewView.surfaceProvider }

    val imageAnalysis = ImageAnalysis.Builder()
        .setResolutionSelector(
            ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(640, 480),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                    )
                )
                .build()
        )
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
        .build()
        .also { analysis ->
            analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                // 前置摄像头对输入做水平镜像，使关键点坐标与镜像显示的预览一致。
                helper.detectLiveStream(imageProxy, isFrontCamera = isFrontCamera)
            }
        }

    cameraProvider.unbindAll()
    return try {
        cameraProvider.bindToLifecycle(
            lifecycleOwner,
            cameraSelector,
            preview,
            imageAnalysis,
            videoCapture,
        )
        true
    } catch (t: Throwable) {
        // 三路流并非所有设备都支持；录制不可用时仍保证姿态识别可用。
        Log.w(CAMERA_TAG, "无法同时绑定预览、推理与录制用例，退化为仅姿态识别", t)
        cameraProvider.unbindAll()
        cameraProvider.bindToLifecycle(
            lifecycleOwner,
            cameraSelector,
            preview,
            imageAnalysis,
        )
        false
    }
}

private suspend fun Context.awaitCameraProvider(): ProcessCameraProvider =
    suspendCancellableCoroutine { continuation ->
        val future = ProcessCameraProvider.getInstance(this)
        continuation.invokeOnCancellation { future.cancel(true) }
        future.addListener(
            {
                try {
                    continuation.resume(future.get())
                } catch (t: Throwable) {
                    continuation.resumeWithException(t)
                }
            },
            ContextCompat.getMainExecutor(this),
        )
    }
