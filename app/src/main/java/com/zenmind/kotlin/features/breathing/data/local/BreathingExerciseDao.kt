package com.zenmind.kotlin.features.breathing.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface BreathingExerciseDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(exercises: List<BreathingExerciseEntity>)

    @Query("DELETE FROM breathing_exercises")
    suspend fun deleteAll()

    @Query("SELECT * FROM breathing_exercises ORDER BY id")
    suspend fun getAll(): List<BreathingExerciseEntity>

    @Query("SELECT * FROM breathing_exercises WHERE id = :id")
    suspend fun getById(id: Int): BreathingExerciseEntity?

    /**
     * Reemplaza la cache completa por el catalogo del backend.
     * Borra e inserta en una sola transaccion.
     */
    @Transaction
    suspend fun replaceAll(exercises: List<BreathingExerciseEntity>) {
        deleteAll()
        insertAll(exercises)
    }
}
