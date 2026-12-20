package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PasswordDao {
    @Query("SELECT * FROM passwords ORDER BY updatedAt DESC")
    fun getAllPasswords(): Flow<List<PasswordItem>>

    @Query("SELECT * FROM passwords WHERE origin = :origin ORDER BY updatedAt DESC")
    suspend fun getPasswordsForOrigin(origin: String): List<PasswordItem>

    @Query("SELECT * FROM passwords WHERE id = :id LIMIT 1")
    suspend fun getPasswordById(id: String): PasswordItem?

    @Query("SELECT COUNT(*) FROM passwords")
    fun observePasswordCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPassword(item: PasswordItem)

    @Query("DELETE FROM passwords WHERE id = :id")
    suspend fun deletePassword(id: String)

    @Query("DELETE FROM passwords")
    suspend fun clearAllPasswords()
}
