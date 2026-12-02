package com.zenmind.kotlin.features.breathing.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenmind.kotlin.features.breathing.data.AccelerometerMotionSource
import com.zenmind.kotlin.features.breathing.data.BreathingRepository
import com.zenmind.kotlin.features.breathing.model.BreathingExercise
import com.zenmind.kotlin.features.breathing.model.MotionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Dispatcher

/**
 * Recorre las fases (inhala/sosten/exhala) segundo a segundo y
 * repite el ejercicio durante la cantidad de ciclos indicada.
 *
 * Si recibe un sensor de movimiento, adapta la sesion: Avisa que
 * apoye el telefono antes de empezar, o pausa si hay movimiento
 * sostenido durante la sesion.
 */
class BreathingViewModel(
    private val motionSource: AccelerometerMotionSource? = null,
    private val repository: BreathingRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(BreathingUiState())
    val uiState: StateFlow<BreathingUiState> = _uiState.asStateFlow()

    private var exercise: BreathingExercise? = null
    private var timerJob: Job? = null
    private var currentEjercicioId: Int = 1

    private var cycleIndex = 1
    private var stepIndex = 0
    private var secondsRemaining = 0

    init {
        observeMotion()
    }

    // Escucha el sensor y reacciona segun el estado de la sesion.
    private fun observeMotion() {
        val source = motionSource ?: return
        viewModelScope.launch {
            source.motion().collect { motion ->
                val moving = motion == MotionState.Moving
                when (_uiState.value.status) {
                    SessionStatus.Idle -> {
                        _uiState.update {
                            it.copy(message = if (moving) "Apoya el teléfono o siéntate" else null)
                        }
                    }
                    SessionStatus.Running -> {
                        _uiState.update {
                            it.copy(message = if (moving) "Apoya el teléfono o siéntate" else null)
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    fun start(exercise: BreathingExercise) {
        this.exercise = exercise
        this.currentEjercicioId = exercise.id
        timerJob?.cancel()
        cycleIndex = 1
        stepIndex = 0
        secondsRemaining = 0
        _uiState.value = BreathingUiState(
            status = SessionStatus.Running,
            totalCycles = exercise.cycles
        )
        runSession()
    }

    /* Corrutina temporizador */
    private fun runSession() {
        val ex = exercise ?: return
        timerJob = viewModelScope.launch {
            while ( cycleIndex <= ex.cycles ) {
                _uiState.update { it.copy(currentCycle = cycleIndex) }
                while ( stepIndex < ex.steps.size ) {
                    val step = ex.steps[stepIndex]
                    val startSecond = if ( secondsRemaining > 0 ) secondsRemaining else step.seconds
                    _uiState.update { it.copy(phase = step.phase, secondsLeft = startSecond) }
                    for ( second in startSecond downTo 1) {
                        secondsRemaining = second
                        _uiState.update { it.copy(secondsLeft = second) }
                        delay(1000)
                    }
                    secondsRemaining = 0
                    stepIndex++
                }
                stepIndex = 0
                cycleIndex++
            }
            _uiState.update {
                it.copy(status = SessionStatus.Finished, phase = null, secondsLeft = 0, message = "¡Sesión completada!")
            }
            launch(Dispatchers.IO) {
                repository?.guardarSesion(ejercicioId = currentEjercicioId)
            }
        }
    }

    fun pause(message: String? = null) {
        if (_uiState.value.status != SessionStatus.Running) return
        timerJob?.cancel()
        _uiState.update { it.copy(status = SessionStatus.Paused, message = message) }
    }

    fun resume() {
        if (_uiState.value.status != SessionStatus.Paused) return
        _uiState.update { it.copy(status = SessionStatus.Running, message = null) }
        runSession()
    }

    fun finish() {
        timerJob?.cancel()
        _uiState.update {
            it.copy(status = SessionStatus.Finished, phase = null, secondsLeft = 0, message = null)
        }
    }

    override fun onCleared() {
        timerJob?.cancel()
        super.onCleared()
    }
}
