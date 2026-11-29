package com.example.dolook.video

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 使用 CameraX [VideoCapture] 录制相机原始画面（不含姿态骨架叠加层），
 * 并写入系统相册的 `Movies/DoLook` 目录。
 *
 * 设计取舍：
 * - **只录原始画面**：录制的是相机的真实输出，不包含 Compose/Canvas 叠加的骨架，
 *   便于回看动作本身，也方便后续离线分析。
 * - **不录声音**：开启音频需要额外申请麦克风权限，训练场景下画面已足够，
 *   因此这里不调用 `withAudioEnabled()`，也不需要 `RECORD_AUDIO` 权限。
 * - **系统相册**：通过 MediaStore 保存，录制完成后用户可以直接在相册/图库中找到，
 *   不需要额外的存储权限（Android 10+ 由 MediaStore 管理）。
 *
 * 所有回调都在主线程触发；[start] / [stop] 也应在主线程调用。
 */
class RawVideoRecorder(
    context: Context,
    private val videoCapture: VideoCapture<Recorder>,
) {

    private val appContext = context.applicationContext
    private var recording: Recording? = null
    private var stopping = false

    /** 是否已开始录制（停止请求发出后会立即返回 false，但文件可能仍在收尾）。 */
    val isRecording: Boolean
        get() = recording != null && !stopping

    /** 一段已保存的原始视频。 */
    data class SavedVideo(
        val uri: Uri,
        val displayName: String,
        val durationMs: Long,
        val sizeBytes: Long,
    )

    /** 录制过程中的状态回调。 */
    sealed interface Event {
        /** 录制真正开始。 */
        data object Started : Event

        /** 录制结束且文件已写入相册。 */
        data class Saved(val video: SavedVideo) : Event

        /** 录制失败或被系统中断。 */
        data class Failed(val message: String) : Event
    }

    /**
     * 开始一段新录制。
     *
     * @return 是否成功提交录制请求。即使返回 true，也要等 [Event.Started] 才表示
     *   编码器已真正开始工作；若同步失败会立即回调 [Event.Failed] 并返回 false。
     */
    fun start(onEvent: (Event) -> Unit): Boolean {
        if (recording != null) return false

        val displayName = buildDisplayName()
        val outputOptions = MediaStoreOutputOptions.Builder(
            appContext.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        )
            .setContentValues(
                ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, RELATIVE_PATH)
                    put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis())
                },
            )
            .build()

        return try {
            recording = videoCapture.output
                .prepareRecording(appContext, outputOptions)
                .start(ContextCompat.getMainExecutor(appContext)) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> onEvent(Event.Started)

                        is VideoRecordEvent.Finalize -> {
                            recording = null
                            stopping = false
                            if (event.hasError()) {
                                onEvent(Event.Failed(describeError(event.error)))
                            } else {
                                val stats = event.recordingStats
                                onEvent(
                                    Event.Saved(
                                        SavedVideo(
                                            uri = event.outputResults.outputUri,
                                            displayName = displayName,
                                            durationMs = stats.recordedDurationNanos / NANOS_PER_MILLI,
                                            sizeBytes = stats.numBytesRecorded,
                                        ),
                                    ),
                                )
                            }
                        }

                        else -> Unit
                    }
                }
            true
        } catch (t: Throwable) {
            recording = null
            stopping = false
            onEvent(Event.Failed(t.message ?: "录制启动失败"))
            false
        }
    }

    /** 请求停止当前录制；最终结果通过 [Event.Saved] / [Event.Failed] 回调。 */
    fun stop() {
        val current = recording ?: return
        if (stopping) return
        stopping = true
        current.stop()
    }

    private fun buildDisplayName(): String {
        val timestamp = DISPLAY_NAME_FORMAT.format(LocalDateTime.now())
        return "DoLook_$timestamp.mp4"
    }

    private fun describeError(error: Int): String = when (error) {
        VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> "存储空间不足，视频未保存"
        VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED -> "视频达到大小上限，已停止录制"
        VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED -> "视频达到时长上限，已停止录制"
        VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE -> "相机被系统中断，录制已停止"
        VideoRecordEvent.Finalize.ERROR_INVALID_OUTPUT_OPTIONS -> "视频输出参数无效"
        VideoRecordEvent.Finalize.ERROR_ENCODING_FAILED -> "视频编码失败，请重试"
        VideoRecordEvent.Finalize.ERROR_RECORDER_ERROR -> "录制器异常，请重试"
        VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA -> "没有录制到有效画面"
        else -> "录制失败（错误码 $error）"
    }

    companion object {
        /** 相册中的子目录（位于 Movies 下）。 */
        const val ALBUM_NAME = "DoLook"

        /** MediaStore 使用的相对路径。 */
        val RELATIVE_PATH = "${Environment.DIRECTORY_MOVIES}/$ALBUM_NAME"

        private const val NANOS_PER_MILLI = 1_000_000L

        private val DISPLAY_NAME_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)
    }
}
