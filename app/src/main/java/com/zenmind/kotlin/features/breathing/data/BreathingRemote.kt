package com.zenmind.kotlin.features.breathing.data

import com.zenmind.kotlin.features.breathing.data.local.BreathingSessionEntity
import com.zenmind.kotlin.features.breathing.data.local.BreathingSyncWorker
import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.zenmind.kotlin.core.network.ApiClient
import com.zenmind.kotlin.core.storage.TokenStorage
import com.zenmind.kotlin.features.breathing.data.local.BreathingExerciseDao
import com.zenmind.kotlin.features.breathing.data.local.BreathingPreferences
import com.zenmind.kotlin.features.breathing.data.local.BreathingSessionDao
import com.zenmind.kotlin.features.breathing.model.BreathingExercise
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.GET
import java.util.concurrent.TimeUnit
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class CrearSesionRequest(
    val ejercicioId: Any
)
data class SesionResponse(
    val id: Int
)
data class UpdateExerciseRequest(
    val usageCount: Int,
    val ratingCount: Int,
    val ratingAvg: String
)

data class PatronDto (
    val inhalar: Int? = null,
    val sostener: Int? = null,
    val exhalar: Int? = null,
    val sostener2: Int? = null,
    val ciclos: Int? = null
)

data class EjercicioDto(
    val id: String,
    val titulo: String,
    val descripcion: String?,
    val duracion: Int,
    val patron: PatronDto,
    val vibra: Boolean,
    val usageCount: Int = 0,
    val ratingAvg: String = "0",
    val ratingCount: Int = 0
)

interface BreathingApiService {
    @POST("api/v1/respira/sesiones")
    suspend fun crearSesion(
        @Header("Authorization") authorization: String,
        @Body request: CrearSesionRequest
    ): Response<SesionResponse>

    @PATCH("api/v1/respira/sesiones/{id}/completar")
    suspend fun completarSesion(
        @Header("Authorization") authorization: String,
        @Path("id") id: Int
    ): Response<SesionResponse>

    @GET("api/v1/respira/ejercicios")
    suspend fun getEjercicios(): Response<List<EjercicioDto>>

    @GET("api/v1/respira/ejercicios/{id}")
    suspend fun getEjercicio(
        @Header("Authorization") authorization: String,
        @Path("id") id: String
    ): Response<EjercicioDto>

    @PUT("api/v1/respira/ejercicios/{id}")
    suspend fun updateEjercicio(
        @Header("Authorization") authorization: String,
        @Path("id") id: String,
        @Body request: UpdateExerciseRequest
    ): Response<EjercicioDto>
}

class BreathingRepository(
    private val dao: BreathingSessionDao,
    private val exerciseDao: BreathingExerciseDao,
    private val preferences: BreathingPreferences,
    private val context: Context,
) {
    private val memoryCache = LruCache<Int, BreathingExercise>(20)

    private val service: BreathingApiService by lazy {
        ApiClient.retrofit.create(BreathingApiService::class.java)
    }

    /**
     * Solo lee Room, pinta rádio, sirve sin red
     */
    suspend fun getCachedExercises(): List<BreathingExercise> = withContext(Dispatchers.IO) {
        exerciseDao.getAll().map { it.toExercise() }
    }

    /**
     * Intenta actualizar desde la red y devuelve lo que quedo en Room.
     * */
    suspend fun refreshExercises(): List<BreathingExercise> = withContext(Dispatchers.IO) {
        try {
            val response = service.getEjercicios()
            if (response.isSuccessful) {
                response.body()?.let { dtos ->
                    exerciseDao.replaceAll(dtos.map { it.toEntity() })
                }
            }
        } catch (e: Exception) {
            android.util.Log.d("BreathingCache", "Sin red, usando cache: ${e.message}")
        }
        val exercises = exerciseDao.getAll().map { it.toExercise() }

        val fav = preferences.getFavorite()
        if (fav != null && exercises.none { it.id == fav }) {
            preferences.clearFavorite()
        }

        // Mantiene la RAM alineada con Room
        memoryCache.evictAll()
        exercises.forEach { memoryCache.put(it.id, it) }
        exercises
    }

    /**
     * Busqueda por id: RAM primero, luego Room.
     * */
    suspend fun getExercise(id: Int): BreathingExercise? {
        memoryCache.get(id)?.let { return it }
        val fromDisk = withContext(Dispatchers.IO) { exerciseDao.getById(id)?.toExercise() }
        fromDisk?.let { memoryCache.put(id, it) }
        return fromDisk
    }

    fun getFavorite(): Int? = preferences.getFavorite()

    fun setFavorite(ejercicioId: Int) = preferences.setFavorite(ejercicioId)

    fun clearFavorite() = preferences.clearFavorite()
    
    /**
     * Registra una sesion completada de forma local y encola la
     * sincronizacion con el backend.
     * El envio al backend lo hace el worker cuando haya red.
     */
    suspend fun guardarSesion(ejercicioId: Int) {
        val id = dao.insert(
            BreathingSessionEntity(
                ejercicioId = ejercicioId,
                completedAt = System.currentTimeMillis()
            )
        )
        android.util.Log.d("BreathingSync", "Insertado en Room id=$id, total=${dao.countAll()}")
        enqueueSync()
        android.util.Log.d("BreathingSync", "Worker encolado")
    }

    private fun enqueueSync() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<BreathingSyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "breathing_sync",
            ExistingWorkPolicy.REPLACE,
            request
        )
    }
}
