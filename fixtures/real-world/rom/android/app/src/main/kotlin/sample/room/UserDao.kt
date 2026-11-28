package sample.room

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

/** Room が UserDao_Impl を作る。 */
@Dao
interface UserDao {
    @Insert
    fun insert(user: User): Long

    @Query("SELECT * FROM User ORDER BY name")
    fun all(): List<User>

    @Query("SELECT * FROM User WHERE age >= :minAge ORDER BY name")
    fun olderThan(minAge: Int): List<User>
}
