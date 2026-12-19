package studio.fletch.clipper.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import studio.fletch.clipper.render.ExportConfig

data class ExportRequest(
    val videoUrl: String,
    val clipTitle: String,
    val startSec: Double,
    val endSec: Double,
    val words: List<TranscriptWord>,
    val config: ExportConfig
)

data class ClipJobState(
    val running: Boolean = false,
    val activeTask: String = "",
    val stageLabel: String = "",
    val stageProgress: Float = 0f,
    val errorMsg: String? = null,
    val successMsg: String? = null,
    val analysisResult: AnalysisResult? = null,
    val clipsRefreshTick: Int = 0,
    val gameplayRefreshTick: Int = 0
)

object ClipJobManager {
    private val _state = MutableStateFlow(ClipJobState())
    val state: StateFlow<ClipJobState> = _state.asStateFlow()

    @Volatile
    var pendingExport: ExportRequest? = null

    fun setRunning(task: String, progress: Float, label: String) {
        _state.update {
            it.copy(
                running = true,
                activeTask = task,
                stageProgress = progress,
                stageLabel = label,
                errorMsg = null,
                successMsg = null
            )
        }
    }

    fun setAnalysisComplete(result: AnalysisResult) {
        _state.update {
            it.copy(
                running = false,
                activeTask = "",
                stageProgress = 1f,
                stageLabel = "Done",
                errorMsg = null,
                successMsg = "Found ${result.hooks.size} viral hooks — tap Export Clip on any card.",
                analysisResult = result
            )
        }
    }

    fun setExportComplete(message: String) {
        _state.update {
            it.copy(
                running = false,
                activeTask = "",
                stageProgress = 1f,
                stageLabel = "Exported",
                errorMsg = null,
                successMsg = message,
                clipsRefreshTick = it.clipsRefreshTick + 1
            )
        }
    }

    fun setGameplayComplete(message: String) {
        _state.update {
            it.copy(
                running = false,
                activeTask = "",
                stageProgress = 1f,
                stageLabel = "Saved",
                errorMsg = null,
                successMsg = message,
                gameplayRefreshTick = it.gameplayRefreshTick + 1
            )
        }
    }

    fun bumpGameplayRefresh() {
        _state.update { it.copy(gameplayRefreshTick = it.gameplayRefreshTick + 1) }
    }

    fun setError(message: String) {
        _state.update {
            it.copy(
                running = false,
                activeTask = "",
                errorMsg = message
            )
        }
    }

    fun clearNotices() {
        _state.update { it.copy(errorMsg = null, successMsg = null) }
    }
}
