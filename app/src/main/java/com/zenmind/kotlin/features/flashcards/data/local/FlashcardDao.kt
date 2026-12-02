package com.zenmind.kotlin.features.flashcards.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

@Dao
interface FlashcardDao {

    @Query("SELECT * FROM flashcard_temas")
    suspend fun getAllTemas(): List<FlashcardTemaEntity>

    @Upsert
    suspend fun upsertTemas(temas: List<FlashcardTemaEntity>)

    @Query("DELETE FROM flashcard_temas")
    suspend fun deleteAllTemas()

    /**
     * Reemplaza todos los temas por el catalogo del backend. Borra e
     * inserta en una transaccion.
     *
     * No toca las cards. Cada detalle refresca sus propias cards con
     * replaceCardsForTema, asi que las cards ya cacheadas siguen
     * disponibles sin conexion.
     */
    @Transaction
    suspend fun replaceAllTemas(temas: List<FlashcardTemaEntity>) {
        deleteAllTemas()
        upsertTemas(temas)
    }

    @Query("SELECT * FROM flashcard_cards WHERE temaId = :temaId")
    suspend fun getCardsForTema(temaId: String): List<FlashcardCardEntity>

    @Upsert
    suspend fun upsertCards(cards: List<FlashcardCardEntity>)

    @Query("DELETE FROM flashcard_cards WHERE temaId = :temaId")
    suspend fun deleteCardsForTema(temaId: String)

    /**
     * Reemplaza las cards de un tema por las que trae el backend.
     * Borra e inserta en una sola transaccion.
     */
    @Transaction
    suspend fun replaceCardsForTema(temaId: String, cards: List<FlashcardCardEntity>) {
        deleteCardsForTema(temaId)
        upsertCards(cards)
    }

    @Insert
    suspend fun insertReaction(reaction: FlashcardReactionEntity): Long

    @Query("SELECT * FROM pending_flashcard_reactions WHERE synced = 0 ORDER BY id")
    suspend fun getPendingReactions(): List<FlashcardReactionEntity>

    @Query("UPDATE pending_flashcard_reactions SET synced = 1 WHERE id = :id")
    suspend fun markReactionSynced(id: Long)

    /**
     * Ultima reaccion registrada localmente por cada card (la de id mas
     * alto, es decir la mas reciente). Sirve para reconstruir el estado
     * de los botones like/dislike sin conexion.
     */
    @Query(
        """
        SELECT * FROM pending_flashcard_reactions
        WHERE id IN (SELECT MAX(id) FROM pending_flashcard_reactions GROUP BY flashcardId)
        """
    )
    suspend fun getLocalReactions(): List<FlashcardReactionEntity>
}
