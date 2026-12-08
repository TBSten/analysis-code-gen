package sample.room

import androidx.room.Entity
import androidx.room.PrimaryKey

/** テーブル User の 1 行。 */
@Entity
data class User(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val age: Int,
)
