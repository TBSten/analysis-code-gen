// PATTERN: ROM-O-0002
// TITLE: 埋め込み・関連（Relation）・TypeConverter・SELECT * の射影を KMP で使う（expandProjection）
// PROCESSORS: room
// EXPECT: ok
// OPTIONS: room.expandProjection=true
// ORIGIN: own
// STATUS: candidate
// NOTE: オプションが効く入力。expandProjection=true のとき SELECT * を必要な列だけに展開する。SourceSet が 2 つなので Gradle のビルドで比べる（ADR-162）
// FILE: shared/commonMain/com/example/rom/relation/Library.kt
package com.example.rom.relation

import androidx.room.ConstructedBy
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters

data class Address(val city: String, val zip: String)

@Entity
data class Author(
    @PrimaryKey val id: Long,
    val name: String,
    @Embedded val address: Address,
)

@Entity
data class Book(
    @PrimaryKey val id: Long,
    val authorId: Long,
    val title: String,
    val tags: List<String>,
)

data class AuthorWithBooks(
    @Embedded val author: Author,
    @Relation(parentColumn = "id", entityColumn = "authorId") val books: List<Book>,
)

class Converters {
    @TypeConverter
    fun fromTags(tags: List<String>): String = tags.joinToString(",")

    @TypeConverter
    fun toTags(value: String): List<String> = if (value.isEmpty()) emptyList() else value.split(',')
}

@Dao
interface LibraryDao {
    @Insert
    suspend fun insertAuthor(author: Author)

    @Insert
    suspend fun insertBook(book: Book)

    @Transaction
    @Query("SELECT * FROM Author")
    suspend fun authorsWithBooks(): List<AuthorWithBooks>
}

@Database(entities = [Author::class, Book::class], version = 1, exportSchema = false)
@TypeConverters(Converters::class)
@ConstructedBy(LibraryDatabaseConstructor::class)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
}

@Suppress("KotlinNoActualForExpect", "NO_ACTUAL_FOR_EXPECT")
expect object LibraryDatabaseConstructor : RoomDatabaseConstructor<LibraryDatabase> {
    override fun initialize(): LibraryDatabase
}
// FILE: shared/jvmMain/com/example/rom/relation/JvmLibrary.kt
package com.example.rom.relation

object JvmLibrary {
    const val PLATFORM = "jvm"
}
