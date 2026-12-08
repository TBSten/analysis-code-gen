package sample.room

import androidx.room.Database
import androidx.room.RoomDatabase

/** Room が AppDatabase_Impl を作る。 */
@Database(entities = [User::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao
}
