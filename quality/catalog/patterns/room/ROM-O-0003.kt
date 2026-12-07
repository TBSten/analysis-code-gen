// PATTERN: ROM-O-0003
// TITLE: スキーマを書き出す Database を KMP で使う（schemaLocation）
// PROCESSORS: room
// EXPECT: ok
// TAGS: room.option=room.schemaLocation
// ORIGIN: own
// STATUS: candidate
// NOTE: オプションが効く入力。exportSchema=true で room.schemaLocation が無いと警告し、あれば JSON を書き出す。SourceSet が 2 つなので Gradle のビルドで比べる（ADR-162）
// FILE: shared/commonMain/com/example/rom/schema/Tasks.kt
package com.example.rom.schema

import androidx.room.ConstructedBy
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor

@Entity
data class Task(
    @PrimaryKey val id: Long,
    val done: Boolean,
)

@Dao
interface TaskDao {
    @Insert
    suspend fun insert(task: Task)

    @Query("SELECT COUNT(*) FROM Task WHERE done = 0")
    suspend fun remaining(): Int
}

@Database(entities = [Task::class], version = 1, exportSchema = true)
@ConstructedBy(TaskDatabaseConstructor::class)
abstract class TaskDatabase : RoomDatabase() {
    abstract fun taskDao(): TaskDao
}

@Suppress("KotlinNoActualForExpect", "NO_ACTUAL_FOR_EXPECT")
expect object TaskDatabaseConstructor : RoomDatabaseConstructor<TaskDatabase> {
    override fun initialize(): TaskDatabase
}
// FILE: shared/jvmMain/com/example/rom/schema/JvmTasks.kt
package com.example.rom.schema

object JvmTasks {
    const val PLATFORM = "jvm"
}
