// PATTERN: ROM-O-0001
// TITLE: Entity・Dao・Database を commonMain に置き、JVM 側に補助を置く KMP（schema は書き出さない）
// PROCESSORS: room
// EXPECT: ok
// OPTIONS: room.generateKotlin=true, room.incremental=false
// ORIGIN: own
// STATUS: candidate
// NOTE: オプションが効く入力。KMP（非 Android）の Room は DAO が suspend で、expect object のコンストラクタの actual を Processor が作る。SourceSet が 2 つなので同じプロセス内の K では確かめられず、Gradle のビルドで比べる（ADR-162）
// FILE: shared/commonMain/com/example/rom/basic/Notes.kt
package com.example.rom.basic

import androidx.room.ConstructedBy
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor

@Entity(tableName = "note")
data class Note(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val body: String?,
)

@Dao
interface NoteDao {
    @Insert
    suspend fun insert(note: Note): Long

    @Query("SELECT * FROM note ORDER BY title")
    suspend fun all(): List<Note>

    @Query("SELECT * FROM note WHERE title = :title")
    suspend fun byTitle(title: String): Note?
}

@Database(entities = [Note::class], version = 1, exportSchema = false)
@ConstructedBy(NoteDatabaseConstructor::class)
abstract class NoteDatabase : RoomDatabase() {
    abstract fun noteDao(): NoteDao
}

@Suppress("KotlinNoActualForExpect", "NO_ACTUAL_FOR_EXPECT")
expect object NoteDatabaseConstructor : RoomDatabaseConstructor<NoteDatabase> {
    override fun initialize(): NoteDatabase
}
// FILE: shared/jvmMain/com/example/rom/basic/JvmNotes.kt
package com.example.rom.basic

object JvmNotes {
    const val PLATFORM = "jvm"
}
