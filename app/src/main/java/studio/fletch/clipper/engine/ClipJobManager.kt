package studio.fletch.clipper.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ClipJobState(
    val running: Boolean = false,
    val stageLabel: String = "",
    val stageProgress: Float = 0f,
    val errorMsg: String? = null,
    val analysisResult: AnalysisResult? = null
)

object ClipJobManager {
    private val _state = MutableStateFlow(ClipJobState())
    val state: StateFlow<ClipJobState> = _state.asStateFlow()

    fun setRunning(progress: Float, label: String) {
        _state.update {
            it.copy(
                running = true,
                stageProgress = progress,
                stageLabel = label,
                errorMsg = null
            )
        }
    }

    fun setComplete(result: AnalysisResult) {
        _state.update {
            it.copy(
                running = false,
                stageProgress = 1f,
                stageLabel = "Done",
                errorMsg = null,
                analysisResult = result
            )
        }
    }

    fun setError(message: String) {
        _state.update {
            it.copy(
                running = false,
                errorMsg = message
            )
        }
    }

    fun clearError() {
        _state.update { it.copy(errorMsg = null) }
    }
}
