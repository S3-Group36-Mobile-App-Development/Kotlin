package com.zenmind.kotlin.features.flashcards.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.zenmind.kotlin.core.network.ApiClient
import com.zenmind.kotlin.features.flashcards.data.local.FlashcardDao
import com.zenmind.kotlin.features.flashcards.data.local.FlashcardReactionEntity
import com.zenmind.kotlin.features.flashcards.data.local.FlashcardsSyncWorker
import com.zenmind.kotlin.features.flashcards.model.FlashcardCardDto
import com.zenmind.kotlin.features.flashcards.model.FlashcardTemaDto
import com.zenmind.kotlin.features.flashcards.model.ReaccionRequest
import com.zenmind.kotlin.features.flashcards.model.ReaccionResponse
import com.zenmind.kotlin.features.flashcards.model.UserReactionDto
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit
import android.util.LruCache

interface FlashcardsApiService {
    @GET("api/v1/flashcards/temas")
    suspend fun getTemas(
        @Query("categoria") categoria: String? = null
    ): Response<List<FlashcardTemaDto>>

    @GET("api/v1/flashcards/temas/{id}")
    suspend fun getTemaDetail(
        @Path("id") id: String
    ): Response<FlashcardTemaDto>

    @GET("api/v1/flashcards/categorias")
    suspend fun getCategorias(): Response<List<String>>

    @GET("api/v1/flashcards/reacciones")
    suspend fun getReacciones(
        @Header("Authorization") authorization: String
    ): Response<List<UserReactionDto>>

    @PUT("api/v1/flashcards/{id}/reaccion")
    suspend fun upsertReaccion(
        @Header("Authorization") authorization: String,
        @Path("id") id: String,
        @Body request: ReaccionRequest
    ): Response<ReaccionResponse>

    @DELETE("api/v1/flashcards/{id}/reaccion")
    suspend fun deleteReaccion(
        @Header("Authorization") authorization: String,
        @Path("id") id: String
    ): Response<Map<String, Boolean>>
}

class FlashCardsRepository(
    private val dao: FlashcardDao,
    private val context: Context
) {
    val detailCache = LruCache<String, FlashcardTemaDto>(10)

    private val service: FlashcardsApiService by lazy {
        ApiClient.retrofit.create(FlashcardsApiService::class.java)
    }

    suspend fun getTemas(categoria: String? = null): List<FlashcardTemaDto> {
        try {
            val response = service.getTemas(categoria)
            if (response.isSuccessful) {
                response.body()?.let { temas ->
                    android.util.Log.d("FlashcardsRepo", "Temas recibidos de red: ${temas.size}")

                    // Reemplaza la cache completa
                    dao.replaceAllTemas(temas.map { it.toEntity() })
                    val vigentes = temas.map { it.id }.toSet()
                    detailCache.snapshot().keys.filter { it !in vigentes }.forEach { detailCache.remove(it) }
                }
            } else {
                android.util.Log.e("FlashcardsRepo", "Error getTemas body: ${response.errorBody()?.string()}")
            }
        } catch (e: Exception) {
            android.util.Log.e("FlashcardsRepo", "Excepcion getTemas: ${e.message}", e)
        }
        val localTemas = dao.getAllTemas()
        android.util.Log.d("FlashcardsRepo", "Temas en Room local: ${localTemas.size}")
        return localTemas.map { it.toDto() }
    }

    suspend fun getTemaDetail(id: String): FlashcardTemaDto? {
        try {
            android.util.Log.d("FlashcardsRepo", "Llamando GET /api/v1/flashcards/temas/$id")
            val response = service.getTemaDetail(id)
            android.util.Log.d("FlashcardsRepo", "getTemaDetail code=${response.code()}, isSuccessful=${response.isSuccessful}")
            if (response.isSuccessful) {
                response.body()?.let { tema ->
                    android.util.Log.d("FlashcardsRepo", "Tema detalle recibido: ${tema.titulo}, cards=${tema.cards?.size}")
                    dao.upsertTemas(listOf(tema.toEntity()))
                    tema.cards?.let { cards ->
                        // Reemplaza las cards del tema
                        dao.replaceCardsForTema(id, cards.map { it.toEntity() })
                    }
                    detailCache.put(id, tema)
                    return tema
                }
            } else {
                android.util.Log.e("FlashcardsRepo", "Error getTemaDetail body: ${response.errorBody()?.string()}")
            }
        } catch (e: Exception) {
            android.util.Log.e("FlashcardsRepo", "Excepcion getTemaDetail: ${e.message}", e)
        }

        detailCache.get(id)?.let { return it }

        // Fallback local desde Room
        val localTemas = dao.getAllTemas()
        val matchingTema = localTemas.firstOrNull { it.id == id } ?: return null
        val localCards = dao.getCardsForTema(id)
        android.util.Log.d("FlashcardsRepo", "Fallback local cards para tema $id: ${localCards.size}")

        return FlashcardTemaDto(
            id = matchingTema.id,
            titulo = matchingTema.titulo,
            categoria = matchingTema.categoria,
            iconType = matchingTema.iconType,
            cardsCount = matchingTema.cardsCount,
            totalLikes = matchingTema.totalLikes,
            totalDislikes = matchingTema.totalDislikes,
            cards = localCards.map { it.toDto() }
        )
    }

    suspend fun getReacciones(token: String): Map<String, String> {
        try {
            android.util.Log.d("FlashcardsRepo", "Llamando GET /api/v1/flashcards/reacciones con token=${token.take(8)}...")
            val response = service.getReacciones("Bearer $token")
            android.util.Log.d("FlashcardsRepo", "getReacciones code=${response.code()}, isSuccessful=${response.isSuccessful}")
            if (response.isSuccessful) {
                val body = response.body()
                android.util.Log.d("FlashcardsRepo", "Reacciones recibidas: ${body?.size}, list=$body")

                val merged = (body?.associate { it.flashcardId to it.tipo } ?: emptyMap()).toMutableMap()
                dao.getPendingReactions().forEach { pending ->
                    if (pending.tipo == "DELETE") merged.remove(pending.flashcardId)
                    else merged[pending.flashcardId] = pending.tipo
                }
                return merged
            } else {
                android.util.Log.e("FlashcardsRepo", "Error getReacciones errorBody=${response.errorBody()?.string()}")
            }
        } catch (e: Exception) {
            android.util.Log.e("FlashcardsRepo", "Excepcion getReacciones: ${e.message}", e)
        }
        // Fallback local. Reconstruye el estado desde la ultima reaccion
        // guardada por card. Un "DELETE" significa sin reaccion.
        val local = dao.getLocalReactions()
            .filter { it.tipo != "DELETE" }
            .associate { it.flashcardId to it.tipo }
        android.util.Log.d("FlashcardsRepo", "Fallback reacciones locales: ${local.size}")
        return local
    }

    /**
     * Registra una reaccion de forma offline-first. La guarda como
     * pendiente en Room y encola el worker, que la envia al backend
     * cuando haya red. La escritura local nunca falla, asi que la
     * reaccion no se pierde aunque no haya conexion.
     */
    suspend fun likeCard(cardId: String, token: String): Boolean =
        enqueueReaction(cardId, "LIKE")

    suspend fun dislikeCard(cardId: String, token: String): Boolean =
        enqueueReaction(cardId, "DISLIKE")

    suspend fun removeReaction(cardId: String, token: String): Boolean =
        enqueueReaction(cardId, "DELETE")

    private suspend fun enqueueReaction(cardId: String, tipo: String): Boolean {
        return try {
            val id = dao.insertReaction(
                FlashcardReactionEntity(flashcardId = cardId, tipo = tipo)
            )
            android.util.Log.d("FlashcardsRepo", "Reaccion guardada en Room id=$id, card=$cardId, tipo=$tipo")
            enqueueReactionSync()
            true
        } catch (e: Exception) {
            android.util.Log.e("FlashcardsRepo", "Excepcion encolando reaccion: ${e.message}", e)
            false
        }
    }

    private fun enqueueReactionSync() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<FlashcardsSyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "flashcards_reaction_sync",
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }
}
