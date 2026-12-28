package app.weathertrack.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        RawPullEntity::class, ForecastHourEntity::class, ForecastDayEntity::class, PlaceEntity::class,
        ObservedDayEntity::class, ClimateDayEntity::class, EnergyDayEntity::class,
        ObservedHourEntity::class, PreviousRunHourEntity::class, UserReportEntity::class,
        SourceHourEntity::class, SourceDayEntity::class, FeelingReportEntity::class,
    ],
    version = AppDatabase.VERSION,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun rawPullDao(): RawPullDao
    abstract fun forecastDao(): ForecastDao
    abstract fun placeDao(): PlaceDao
    abstract fun observedDayDao(): ObservedDayDao
    abstract fun climateDayDao(): ClimateDayDao
    abstract fun energyDayDao(): EnergyDayDao
    abstract fun forecastCheckDao(): ForecastCheckDao
    abstract fun userReportDao(): UserReportDao
    abstract fun sourceHourDao(): SourceHourDao
    abstract fun sourceDayDao(): SourceDayDao
    abstract fun feelingReportDao(): FeelingReportDao

    companion object {
        const val NAME = "weathertrack.db"
        /** The schema version: used by @Database above, by the backup check and by the migration tests in CI. */
        const val VERSION = 13

        fun create(context: Context, name: String = NAME): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addMigrations(*Migrations.ALL)
                .build()
    }
}
