package example

import java.sql.Blob
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.OffsetTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.Any
import kotlin.Array
import kotlin.Boolean
import kotlin.ByteArray
import kotlin.IllegalStateException
import kotlin.Int
import kotlin.IntArray
import kotlin.String
import kotlin.Unit
import kotlin.collections.Iterable
import kotlin.jvm.Throws
import norm.ColumnAdapter
import norm.Many
import norm.NormDriver
import norm.RollbackException
import norm.TransactionScope
import norm.TransactionalConnectionProvider
import norm.encodeToSqlArray
import norm.mapElements
import norm.withElementType

public class PostgresQueries(
  private val connectionProvider: TransactionalConnectionProvider,
  private val createdAtLocalAdapter:
      ColumnAdapter<CreatedAtLocal, LocalDateTime> = CreatedAtLocalAdapter(),
  private val emailAdapter: ColumnAdapter<Email, String> = EmailAdapter(),
  private val externalReferenceAdapter:
      ColumnAdapter<ExternalReference, UUID> = ExternalReferenceAdapter(),
  private val largeObjectRefAdapter: ColumnAdapter<LargeObjectRef, Blob> = LargeObjectRefAdapter(),
  private val meetingTimeTzAdapter:
      ColumnAdapter<MeetingTimeTz, OffsetTime> = MeetingTimeTzAdapter(),
  private val moodAdapter: ColumnAdapter<Mood, String> = MoodAdapter(),
  private val openingTimeAdapter: ColumnAdapter<OpeningTime, LocalTime> = OpeningTimeAdapter(),
  private val orderPlacedAtAdapter: ColumnAdapter<OrderPlacedAt, Instant> = OrderPlacedAtAdapter(),
  private val positiveIntegerAdapter:
      ColumnAdapter<PositiveInteger, Int> = PositiveIntegerAdapter(),
  private val preferredDateAdapter:
      ColumnAdapter<PreferredDate, LocalDate> = PreferredDateAdapter(),
  private val thumbnailAdapter: ColumnAdapter<Thumbnail, ByteArray> = ThumbnailAdapter(),
  private val usPostalCodeAdapter: ColumnAdapter<UsPostalCode, String> = UsPostalCodeAdapter(),
  private val workEmailAdapter: ColumnAdapter<WorkEmail, String> = WorkEmailAdapter(),
) : Queries {
  private val driver: NormDriver = NormDriver(connectionProvider)

  @Throws(
    SQLException::class,
    IllegalStateException::class,
  )
  override fun transaction(readOnly: Boolean, body: TransactionScope.() -> Unit) {
    connectionProvider.transaction(readOnly, body)
  }

  @Throws(
    SQLException::class,
    IllegalStateException::class,
    RollbackException::class,
  )
  override fun <R> transactionWithResult(readOnly: Boolean, body: TransactionScope.() -> R): R = connectionProvider.transactionWithResult(readOnly, body)

  @Throws(SQLException::class)
  override fun <T : Any> getUserByEmail(email: Email, mapper: (
    id: Int,
    email: Email,
    work_email: WorkEmail?,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    placed_at: OrderPlacedAt,
    external_ref: ExternalReference?,
    preferred_date: PreferredDate?,
    opening_time: OpeningTime?,
    meeting_time_tz: MeetingTimeTz?,
    created_at_local: CreatedAtLocal?,
    large_object_ref: LargeObjectRef?,
    thumbnail: Thumbnail?,
  ) -> T): T {
    val sql = "SELECT * FROM users WHERE email = ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        emailAdapter.decode(getString(2)),
        getString(3)?.let { workEmailAdapter.decode(it) },
        getInt(4).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) },
        getString(5)?.let { usPostalCodeAdapter.decode(it) },
        moodAdapter.decode(getString(6)),
        getString(7)?.let { moodAdapter.decode(it) },
        getArray(8)?.mapElements { getString(2)?.let { moodAdapter.decode(it) } },
        getArray(9)?.withElementType(this.statement.connection, "int4")?.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } },
        orderPlacedAtAdapter.decode(getObject(10, OffsetDateTime::class.java).toInstant()),
        getObject(11, UUID::class.java)?.let { externalReferenceAdapter.decode(it) },
        getObject(12, LocalDate::class.java)?.let { preferredDateAdapter.decode(it) },
        getObject(13, LocalTime::class.java)?.let { openingTimeAdapter.decode(it) },
        getObject(14, OffsetTime::class.java)?.let { meetingTimeTzAdapter.decode(it) },
        getObject(15, LocalDateTime::class.java)?.let { createdAtLocalAdapter.decode(it) },
        getBlob(16)?.let { largeObjectRefAdapter.decode(it) },
        getBytes(17)?.let { thumbnailAdapter.decode(it) },
      )
    }
    return driver.queryOne(sql, rowReader) {
      setString(1, emailAdapter.encode(email))
    }
  }

  @Throws(SQLException::class)
  override fun <T : Any> getUserByWorkEmail(work_email: WorkEmail, mapper: (
    id: Int,
    email: Email,
    work_email: WorkEmail?,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    placed_at: OrderPlacedAt,
    external_ref: ExternalReference?,
    preferred_date: PreferredDate?,
    opening_time: OpeningTime?,
    meeting_time_tz: MeetingTimeTz?,
    created_at_local: CreatedAtLocal?,
    large_object_ref: LargeObjectRef?,
    thumbnail: Thumbnail?,
  ) -> T): T {
    val sql = "SELECT * FROM users WHERE work_email = ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        emailAdapter.decode(getString(2)),
        getString(3)?.let { workEmailAdapter.decode(it) },
        getInt(4).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) },
        getString(5)?.let { usPostalCodeAdapter.decode(it) },
        moodAdapter.decode(getString(6)),
        getString(7)?.let { moodAdapter.decode(it) },
        getArray(8)?.mapElements { getString(2)?.let { moodAdapter.decode(it) } },
        getArray(9)?.withElementType(this.statement.connection, "int4")?.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } },
        orderPlacedAtAdapter.decode(getObject(10, OffsetDateTime::class.java).toInstant()),
        getObject(11, UUID::class.java)?.let { externalReferenceAdapter.decode(it) },
        getObject(12, LocalDate::class.java)?.let { preferredDateAdapter.decode(it) },
        getObject(13, LocalTime::class.java)?.let { openingTimeAdapter.decode(it) },
        getObject(14, OffsetTime::class.java)?.let { meetingTimeTzAdapter.decode(it) },
        getObject(15, LocalDateTime::class.java)?.let { createdAtLocalAdapter.decode(it) },
        getBlob(16)?.let { largeObjectRefAdapter.decode(it) },
        getBytes(17)?.let { thumbnailAdapter.decode(it) },
      )
    }
    return driver.queryOne(sql, rowReader) {
      setString(1, workEmailAdapter.encode(work_email))
    }
  }

  override fun <T : Any> listUsersByAge(age: PositiveInteger, mapper: (
    id: Int,
    email: Email,
    work_email: WorkEmail?,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    placed_at: OrderPlacedAt,
    external_ref: ExternalReference?,
    preferred_date: PreferredDate?,
    opening_time: OpeningTime?,
    meeting_time_tz: MeetingTimeTz?,
    created_at_local: CreatedAtLocal?,
    large_object_ref: LargeObjectRef?,
    thumbnail: Thumbnail?,
  ) -> T): Many<T> {
    val sql = "SELECT * FROM users WHERE age > ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        emailAdapter.decode(getString(2)),
        getString(3)?.let { workEmailAdapter.decode(it) },
        getInt(4).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) },
        getString(5)?.let { usPostalCodeAdapter.decode(it) },
        moodAdapter.decode(getString(6)),
        getString(7)?.let { moodAdapter.decode(it) },
        getArray(8)?.mapElements { getString(2)?.let { moodAdapter.decode(it) } },
        getArray(9)?.withElementType(this.statement.connection, "int4")?.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } },
        orderPlacedAtAdapter.decode(getObject(10, OffsetDateTime::class.java).toInstant()),
        getObject(11, UUID::class.java)?.let { externalReferenceAdapter.decode(it) },
        getObject(12, LocalDate::class.java)?.let { preferredDateAdapter.decode(it) },
        getObject(13, LocalTime::class.java)?.let { openingTimeAdapter.decode(it) },
        getObject(14, OffsetTime::class.java)?.let { meetingTimeTzAdapter.decode(it) },
        getObject(15, LocalDateTime::class.java)?.let { createdAtLocalAdapter.decode(it) },
        getBlob(16)?.let { largeObjectRefAdapter.decode(it) },
        getBytes(17)?.let { thumbnailAdapter.decode(it) },
      )
    }
    return driver.queryMany(sql, rowReader) {
      setInt(1, positiveIntegerAdapter.encode(age))
    }
  }

  override fun <T : Any> getUsersByZipCode(zip_code: UsPostalCode, mapper: (
    id: Int,
    email: Email,
    work_email: WorkEmail?,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    placed_at: OrderPlacedAt,
    external_ref: ExternalReference?,
    preferred_date: PreferredDate?,
    opening_time: OpeningTime?,
    meeting_time_tz: MeetingTimeTz?,
    created_at_local: CreatedAtLocal?,
    large_object_ref: LargeObjectRef?,
    thumbnail: Thumbnail?,
  ) -> T): Many<T> {
    val sql = "SELECT * FROM users WHERE zip_code = ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        emailAdapter.decode(getString(2)),
        getString(3)?.let { workEmailAdapter.decode(it) },
        getInt(4).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) },
        getString(5)?.let { usPostalCodeAdapter.decode(it) },
        moodAdapter.decode(getString(6)),
        getString(7)?.let { moodAdapter.decode(it) },
        getArray(8)?.mapElements { getString(2)?.let { moodAdapter.decode(it) } },
        getArray(9)?.withElementType(this.statement.connection, "int4")?.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } },
        orderPlacedAtAdapter.decode(getObject(10, OffsetDateTime::class.java).toInstant()),
        getObject(11, UUID::class.java)?.let { externalReferenceAdapter.decode(it) },
        getObject(12, LocalDate::class.java)?.let { preferredDateAdapter.decode(it) },
        getObject(13, LocalTime::class.java)?.let { openingTimeAdapter.decode(it) },
        getObject(14, OffsetTime::class.java)?.let { meetingTimeTzAdapter.decode(it) },
        getObject(15, LocalDateTime::class.java)?.let { createdAtLocalAdapter.decode(it) },
        getBlob(16)?.let { largeObjectRefAdapter.decode(it) },
        getBytes(17)?.let { thumbnailAdapter.decode(it) },
      )
    }
    return driver.queryMany(sql, rowReader) {
      setString(1, usPostalCodeAdapter.encode(zip_code))
    }
  }

  override fun <T : Any> getUsersByMood(current_mood: Mood, mapper: (
    id: Int,
    email: Email,
    work_email: WorkEmail?,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    placed_at: OrderPlacedAt,
    external_ref: ExternalReference?,
    preferred_date: PreferredDate?,
    opening_time: OpeningTime?,
    meeting_time_tz: MeetingTimeTz?,
    created_at_local: CreatedAtLocal?,
    large_object_ref: LargeObjectRef?,
    thumbnail: Thumbnail?,
  ) -> T): Many<T> {
    val sql = "SELECT * FROM users WHERE current_mood = ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        emailAdapter.decode(getString(2)),
        getString(3)?.let { workEmailAdapter.decode(it) },
        getInt(4).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) },
        getString(5)?.let { usPostalCodeAdapter.decode(it) },
        moodAdapter.decode(getString(6)),
        getString(7)?.let { moodAdapter.decode(it) },
        getArray(8)?.mapElements { getString(2)?.let { moodAdapter.decode(it) } },
        getArray(9)?.withElementType(this.statement.connection, "int4")?.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } },
        orderPlacedAtAdapter.decode(getObject(10, OffsetDateTime::class.java).toInstant()),
        getObject(11, UUID::class.java)?.let { externalReferenceAdapter.decode(it) },
        getObject(12, LocalDate::class.java)?.let { preferredDateAdapter.decode(it) },
        getObject(13, LocalTime::class.java)?.let { openingTimeAdapter.decode(it) },
        getObject(14, OffsetTime::class.java)?.let { meetingTimeTzAdapter.decode(it) },
        getObject(15, LocalDateTime::class.java)?.let { createdAtLocalAdapter.decode(it) },
        getBlob(16)?.let { largeObjectRefAdapter.decode(it) },
        getBytes(17)?.let { thumbnailAdapter.decode(it) },
      )
    }
    return driver.queryMany(sql, rowReader) {
      setObject(1, moodAdapter.encode(current_mood), Types.OTHER)
    }
  }

  override fun <T : Any> getUsersPlacedAfter(placed_at: OrderPlacedAt, mapper: (
    id: Int,
    email: Email,
    work_email: WorkEmail?,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    placed_at: OrderPlacedAt,
    external_ref: ExternalReference?,
    preferred_date: PreferredDate?,
    opening_time: OpeningTime?,
    meeting_time_tz: MeetingTimeTz?,
    created_at_local: CreatedAtLocal?,
    large_object_ref: LargeObjectRef?,
    thumbnail: Thumbnail?,
  ) -> T): Many<T> {
    val sql = "SELECT * FROM users WHERE placed_at > ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        emailAdapter.decode(getString(2)),
        getString(3)?.let { workEmailAdapter.decode(it) },
        getInt(4).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) },
        getString(5)?.let { usPostalCodeAdapter.decode(it) },
        moodAdapter.decode(getString(6)),
        getString(7)?.let { moodAdapter.decode(it) },
        getArray(8)?.mapElements { getString(2)?.let { moodAdapter.decode(it) } },
        getArray(9)?.withElementType(this.statement.connection, "int4")?.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } },
        orderPlacedAtAdapter.decode(getObject(10, OffsetDateTime::class.java).toInstant()),
        getObject(11, UUID::class.java)?.let { externalReferenceAdapter.decode(it) },
        getObject(12, LocalDate::class.java)?.let { preferredDateAdapter.decode(it) },
        getObject(13, LocalTime::class.java)?.let { openingTimeAdapter.decode(it) },
        getObject(14, OffsetTime::class.java)?.let { meetingTimeTzAdapter.decode(it) },
        getObject(15, LocalDateTime::class.java)?.let { createdAtLocalAdapter.decode(it) },
        getBlob(16)?.let { largeObjectRefAdapter.decode(it) },
        getBytes(17)?.let { thumbnailAdapter.decode(it) },
      )
    }
    return driver.queryMany(sql, rowReader) {
      setObject(1, OffsetDateTime.ofInstant(orderPlacedAtAdapter.encode(placed_at), ZoneOffset.UTC))
    }
  }

  @Throws(SQLException::class)
  override fun <T : Any> getUserByExternalReference(external_ref: ExternalReference, mapper: (
    id: Int,
    email: Email,
    work_email: WorkEmail?,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    placed_at: OrderPlacedAt,
    external_ref: ExternalReference?,
    preferred_date: PreferredDate?,
    opening_time: OpeningTime?,
    meeting_time_tz: MeetingTimeTz?,
    created_at_local: CreatedAtLocal?,
    large_object_ref: LargeObjectRef?,
    thumbnail: Thumbnail?,
  ) -> T): T {
    val sql = "SELECT * FROM users WHERE external_ref = ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        emailAdapter.decode(getString(2)),
        getString(3)?.let { workEmailAdapter.decode(it) },
        getInt(4).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) },
        getString(5)?.let { usPostalCodeAdapter.decode(it) },
        moodAdapter.decode(getString(6)),
        getString(7)?.let { moodAdapter.decode(it) },
        getArray(8)?.mapElements { getString(2)?.let { moodAdapter.decode(it) } },
        getArray(9)?.withElementType(this.statement.connection, "int4")?.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } },
        orderPlacedAtAdapter.decode(getObject(10, OffsetDateTime::class.java).toInstant()),
        getObject(11, UUID::class.java)?.let { externalReferenceAdapter.decode(it) },
        getObject(12, LocalDate::class.java)?.let { preferredDateAdapter.decode(it) },
        getObject(13, LocalTime::class.java)?.let { openingTimeAdapter.decode(it) },
        getObject(14, OffsetTime::class.java)?.let { meetingTimeTzAdapter.decode(it) },
        getObject(15, LocalDateTime::class.java)?.let { createdAtLocalAdapter.decode(it) },
        getBlob(16)?.let { largeObjectRefAdapter.decode(it) },
        getBytes(17)?.let { thumbnailAdapter.decode(it) },
      )
    }
    return driver.queryOne(sql, rowReader) {
      setObject(1, externalReferenceAdapter.encode(external_ref))
    }
  }

  override fun <T : Any> getUsersByPreferredDate(preferred_date: PreferredDate, mapper: (
    id: Int,
    email: Email,
    work_email: WorkEmail?,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    placed_at: OrderPlacedAt,
    external_ref: ExternalReference?,
    preferred_date: PreferredDate?,
    opening_time: OpeningTime?,
    meeting_time_tz: MeetingTimeTz?,
    created_at_local: CreatedAtLocal?,
    large_object_ref: LargeObjectRef?,
    thumbnail: Thumbnail?,
  ) -> T): Many<T> {
    val sql = "SELECT * FROM users WHERE preferred_date = ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        emailAdapter.decode(getString(2)),
        getString(3)?.let { workEmailAdapter.decode(it) },
        getInt(4).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) },
        getString(5)?.let { usPostalCodeAdapter.decode(it) },
        moodAdapter.decode(getString(6)),
        getString(7)?.let { moodAdapter.decode(it) },
        getArray(8)?.mapElements { getString(2)?.let { moodAdapter.decode(it) } },
        getArray(9)?.withElementType(this.statement.connection, "int4")?.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } },
        orderPlacedAtAdapter.decode(getObject(10, OffsetDateTime::class.java).toInstant()),
        getObject(11, UUID::class.java)?.let { externalReferenceAdapter.decode(it) },
        getObject(12, LocalDate::class.java)?.let { preferredDateAdapter.decode(it) },
        getObject(13, LocalTime::class.java)?.let { openingTimeAdapter.decode(it) },
        getObject(14, OffsetTime::class.java)?.let { meetingTimeTzAdapter.decode(it) },
        getObject(15, LocalDateTime::class.java)?.let { createdAtLocalAdapter.decode(it) },
        getBlob(16)?.let { largeObjectRefAdapter.decode(it) },
        getBytes(17)?.let { thumbnailAdapter.decode(it) },
      )
    }
    return driver.queryMany(sql, rowReader) {
      setObject(1, preferredDateAdapter.encode(preferred_date))
    }
  }

  override fun <T : Any> getUsersByOpeningTime(opening_time: OpeningTime, mapper: (
    id: Int,
    email: Email,
    work_email: WorkEmail?,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    placed_at: OrderPlacedAt,
    external_ref: ExternalReference?,
    preferred_date: PreferredDate?,
    opening_time: OpeningTime?,
    meeting_time_tz: MeetingTimeTz?,
    created_at_local: CreatedAtLocal?,
    large_object_ref: LargeObjectRef?,
    thumbnail: Thumbnail?,
  ) -> T): Many<T> {
    val sql = "SELECT * FROM users WHERE opening_time = ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        emailAdapter.decode(getString(2)),
        getString(3)?.let { workEmailAdapter.decode(it) },
        getInt(4).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) },
        getString(5)?.let { usPostalCodeAdapter.decode(it) },
        moodAdapter.decode(getString(6)),
        getString(7)?.let { moodAdapter.decode(it) },
        getArray(8)?.mapElements { getString(2)?.let { moodAdapter.decode(it) } },
        getArray(9)?.withElementType(this.statement.connection, "int4")?.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } },
        orderPlacedAtAdapter.decode(getObject(10, OffsetDateTime::class.java).toInstant()),
        getObject(11, UUID::class.java)?.let { externalReferenceAdapter.decode(it) },
        getObject(12, LocalDate::class.java)?.let { preferredDateAdapter.decode(it) },
        getObject(13, LocalTime::class.java)?.let { openingTimeAdapter.decode(it) },
        getObject(14, OffsetTime::class.java)?.let { meetingTimeTzAdapter.decode(it) },
        getObject(15, LocalDateTime::class.java)?.let { createdAtLocalAdapter.decode(it) },
        getBlob(16)?.let { largeObjectRefAdapter.decode(it) },
        getBytes(17)?.let { thumbnailAdapter.decode(it) },
      )
    }
    return driver.queryMany(sql, rowReader) {
      setObject(1, openingTimeAdapter.encode(opening_time))
    }
  }

  override fun <T : Any> getUsersByMeetingTimeTz(meeting_time_tz: MeetingTimeTz, mapper: (
    id: Int,
    email: Email,
    work_email: WorkEmail?,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    placed_at: OrderPlacedAt,
    external_ref: ExternalReference?,
    preferred_date: PreferredDate?,
    opening_time: OpeningTime?,
    meeting_time_tz: MeetingTimeTz?,
    created_at_local: CreatedAtLocal?,
    large_object_ref: LargeObjectRef?,
    thumbnail: Thumbnail?,
  ) -> T): Many<T> {
    val sql = "SELECT * FROM users WHERE meeting_time_tz = ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        emailAdapter.decode(getString(2)),
        getString(3)?.let { workEmailAdapter.decode(it) },
        getInt(4).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) },
        getString(5)?.let { usPostalCodeAdapter.decode(it) },
        moodAdapter.decode(getString(6)),
        getString(7)?.let { moodAdapter.decode(it) },
        getArray(8)?.mapElements { getString(2)?.let { moodAdapter.decode(it) } },
        getArray(9)?.withElementType(this.statement.connection, "int4")?.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } },
        orderPlacedAtAdapter.decode(getObject(10, OffsetDateTime::class.java).toInstant()),
        getObject(11, UUID::class.java)?.let { externalReferenceAdapter.decode(it) },
        getObject(12, LocalDate::class.java)?.let { preferredDateAdapter.decode(it) },
        getObject(13, LocalTime::class.java)?.let { openingTimeAdapter.decode(it) },
        getObject(14, OffsetTime::class.java)?.let { meetingTimeTzAdapter.decode(it) },
        getObject(15, LocalDateTime::class.java)?.let { createdAtLocalAdapter.decode(it) },
        getBlob(16)?.let { largeObjectRefAdapter.decode(it) },
        getBytes(17)?.let { thumbnailAdapter.decode(it) },
      )
    }
    return driver.queryMany(sql, rowReader) {
      setObject(1, meetingTimeTzAdapter.encode(meeting_time_tz))
    }
  }

  override fun <T : Any> getUsersByCreatedAtLocal(created_at_local: CreatedAtLocal, mapper: (
    id: Int,
    email: Email,
    work_email: WorkEmail?,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    placed_at: OrderPlacedAt,
    external_ref: ExternalReference?,
    preferred_date: PreferredDate?,
    opening_time: OpeningTime?,
    meeting_time_tz: MeetingTimeTz?,
    created_at_local: CreatedAtLocal?,
    large_object_ref: LargeObjectRef?,
    thumbnail: Thumbnail?,
  ) -> T): Many<T> {
    val sql = "SELECT * FROM users WHERE created_at_local = ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        emailAdapter.decode(getString(2)),
        getString(3)?.let { workEmailAdapter.decode(it) },
        getInt(4).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) },
        getString(5)?.let { usPostalCodeAdapter.decode(it) },
        moodAdapter.decode(getString(6)),
        getString(7)?.let { moodAdapter.decode(it) },
        getArray(8)?.mapElements { getString(2)?.let { moodAdapter.decode(it) } },
        getArray(9)?.withElementType(this.statement.connection, "int4")?.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } },
        orderPlacedAtAdapter.decode(getObject(10, OffsetDateTime::class.java).toInstant()),
        getObject(11, UUID::class.java)?.let { externalReferenceAdapter.decode(it) },
        getObject(12, LocalDate::class.java)?.let { preferredDateAdapter.decode(it) },
        getObject(13, LocalTime::class.java)?.let { openingTimeAdapter.decode(it) },
        getObject(14, OffsetTime::class.java)?.let { meetingTimeTzAdapter.decode(it) },
        getObject(15, LocalDateTime::class.java)?.let { createdAtLocalAdapter.decode(it) },
        getBlob(16)?.let { largeObjectRefAdapter.decode(it) },
        getBytes(17)?.let { thumbnailAdapter.decode(it) },
      )
    }
    return driver.queryMany(sql, rowReader) {
      setObject(1, createdAtLocalAdapter.encode(created_at_local))
    }
  }

  override fun <T : Any> getUsersByLargeObjectRef(large_object_ref: LargeObjectRef, mapper: (
    id: Int,
    email: Email,
    work_email: WorkEmail?,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    placed_at: OrderPlacedAt,
    external_ref: ExternalReference?,
    preferred_date: PreferredDate?,
    opening_time: OpeningTime?,
    meeting_time_tz: MeetingTimeTz?,
    created_at_local: CreatedAtLocal?,
    large_object_ref: LargeObjectRef?,
    thumbnail: Thumbnail?,
  ) -> T): Many<T> {
    val sql = "SELECT * FROM users WHERE large_object_ref = ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        emailAdapter.decode(getString(2)),
        getString(3)?.let { workEmailAdapter.decode(it) },
        getInt(4).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) },
        getString(5)?.let { usPostalCodeAdapter.decode(it) },
        moodAdapter.decode(getString(6)),
        getString(7)?.let { moodAdapter.decode(it) },
        getArray(8)?.mapElements { getString(2)?.let { moodAdapter.decode(it) } },
        getArray(9)?.withElementType(this.statement.connection, "int4")?.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } },
        orderPlacedAtAdapter.decode(getObject(10, OffsetDateTime::class.java).toInstant()),
        getObject(11, UUID::class.java)?.let { externalReferenceAdapter.decode(it) },
        getObject(12, LocalDate::class.java)?.let { preferredDateAdapter.decode(it) },
        getObject(13, LocalTime::class.java)?.let { openingTimeAdapter.decode(it) },
        getObject(14, OffsetTime::class.java)?.let { meetingTimeTzAdapter.decode(it) },
        getObject(15, LocalDateTime::class.java)?.let { createdAtLocalAdapter.decode(it) },
        getBlob(16)?.let { largeObjectRefAdapter.decode(it) },
        getBytes(17)?.let { thumbnailAdapter.decode(it) },
      )
    }
    return driver.queryMany(sql, rowReader) {
      setBlob(1, largeObjectRefAdapter.encode(large_object_ref))
    }
  }

  override fun <T : Any> getUsersByThumbnail(thumbnail: Thumbnail, mapper: (
    id: Int,
    email: Email,
    work_email: WorkEmail?,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    placed_at: OrderPlacedAt,
    external_ref: ExternalReference?,
    preferred_date: PreferredDate?,
    opening_time: OpeningTime?,
    meeting_time_tz: MeetingTimeTz?,
    created_at_local: CreatedAtLocal?,
    large_object_ref: LargeObjectRef?,
    thumbnail: Thumbnail?,
  ) -> T): Many<T> {
    val sql = "SELECT * FROM users WHERE thumbnail = ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        emailAdapter.decode(getString(2)),
        getString(3)?.let { workEmailAdapter.decode(it) },
        getInt(4).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) },
        getString(5)?.let { usPostalCodeAdapter.decode(it) },
        moodAdapter.decode(getString(6)),
        getString(7)?.let { moodAdapter.decode(it) },
        getArray(8)?.mapElements { getString(2)?.let { moodAdapter.decode(it) } },
        getArray(9)?.withElementType(this.statement.connection, "int4")?.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } },
        orderPlacedAtAdapter.decode(getObject(10, OffsetDateTime::class.java).toInstant()),
        getObject(11, UUID::class.java)?.let { externalReferenceAdapter.decode(it) },
        getObject(12, LocalDate::class.java)?.let { preferredDateAdapter.decode(it) },
        getObject(13, LocalTime::class.java)?.let { openingTimeAdapter.decode(it) },
        getObject(14, OffsetTime::class.java)?.let { meetingTimeTzAdapter.decode(it) },
        getObject(15, LocalDateTime::class.java)?.let { createdAtLocalAdapter.decode(it) },
        getBlob(16)?.let { largeObjectRefAdapter.decode(it) },
        getBytes(17)?.let { thumbnailAdapter.decode(it) },
      )
    }
    return driver.queryMany(sql, rowReader) {
      setBytes(1, thumbnailAdapter.encode(thumbnail))
    }
  }

  @Throws(SQLException::class)
  override fun createUser(
    email: Email,
    age: PositiveInteger?,
    zip_code: UsPostalCode?,
    current_mood: Mood,
    previous_mood: Mood?,
  ) {
    val sql = """
        |INSERT INTO users (email, age, zip_code, current_mood, previous_mood)
        |VALUES (?, ?, ?, ?, ?)
        """.trimMargin()
    driver.execute(sql) {
      setString(1, emailAdapter.encode(email))
      age?.let { setInt(2, positiveIntegerAdapter.encode(it)) } ?: setNull(2, Types.INTEGER)
      zip_code?.let { setString(3, usPostalCodeAdapter.encode(it)) } ?: setNull(3, Types.VARCHAR)
      setObject(4, moodAdapter.encode(current_mood), Types.OTHER)
      previous_mood?.let { setObject(5, moodAdapter.encode(it), Types.OTHER) } ?: setNull(5, Types.OTHER)
      execute()
    }
  }

  @Throws(SQLException::class)
  override fun <Input : Any> createUser(
    stream: Iterable<Input>,
    email: (Input) -> Email,
    age: (Input) -> PositiveInteger?,
    zip_code: (Input) -> UsPostalCode?,
    current_mood: (Input) -> Mood,
    previous_mood: (Input) -> Mood?,
    batchSize: Int,
  ): IntArray {
    val sql = """
        |INSERT INTO users (email, age, zip_code, current_mood, previous_mood)
        |VALUES (?, ?, ?, ?, ?)
        """.trimMargin()
    return driver.executeBatch(sql, stream, batchSize) { entry ->
      setString(1, emailAdapter.encode(email(entry)))
      age(entry)?.let { setInt(2, positiveIntegerAdapter.encode(it)) } ?: setNull(2, Types.INTEGER)
      zip_code(entry)?.let { setString(3, usPostalCodeAdapter.encode(it)) } ?: setNull(3, Types.VARCHAR)
      setObject(4, moodAdapter.encode(current_mood(entry)), Types.OTHER)
      previous_mood(entry)?.let { setObject(5, moodAdapter.encode(it), Types.OTHER) } ?: setNull(5, Types.OTHER)
    }
  }

  @Throws(SQLException::class)
  override fun updateUser(
    email: Email?,
    age: PositiveInteger?,
    zipCode: UsPostalCode?,
    id: Int,
  ) {
    val sql = """
        |UPDATE users
        |SET
        |  email = coalesce(?, users.email),
        |  age = coalesce(?, users.age),
        |  zip_code = coalesce(?, users.zip_code)
        |WHERE id = ?
        """.trimMargin()
    driver.execute(sql) {
      email?.let { setString(1, emailAdapter.encode(it)) } ?: setNull(1, Types.VARCHAR)
      age?.let { setInt(2, positiveIntegerAdapter.encode(it)) } ?: setNull(2, Types.INTEGER)
      zipCode?.let { setString(3, usPostalCodeAdapter.encode(it)) } ?: setNull(3, Types.VARCHAR)
      setInt(4, id)
      execute()
    }
  }

  @Throws(SQLException::class)
  override fun <Input : Any> updateUser(
    stream: Iterable<Input>,
    email: (Input) -> Email?,
    age: (Input) -> PositiveInteger?,
    zipCode: (Input) -> UsPostalCode?,
    id: (Input) -> Int,
    batchSize: Int,
  ): IntArray {
    val sql = """
        |UPDATE users
        |SET
        |  email = coalesce(?, users.email),
        |  age = coalesce(?, users.age),
        |  zip_code = coalesce(?, users.zip_code)
        |WHERE id = ?
        """.trimMargin()
    return driver.executeBatch(sql, stream, batchSize) { entry ->
      email(entry)?.let { setString(1, emailAdapter.encode(it)) } ?: setNull(1, Types.VARCHAR)
      age(entry)?.let { setInt(2, positiveIntegerAdapter.encode(it)) } ?: setNull(2, Types.INTEGER)
      zipCode(entry)?.let { setString(3, usPostalCodeAdapter.encode(it)) } ?: setNull(3, Types.VARCHAR)
      setInt(4, id(entry))
    }
  }

  @Throws(SQLException::class)
  override fun updateMood(
    current_mood: Mood,
    previous_mood: Mood?,
    id: Int,
  ) {
    val sql = """
        |UPDATE users
        |SET
        |  current_mood = ?,
        |  previous_mood = ?
        |WHERE id = ?
        """.trimMargin()
    driver.execute(sql) {
      setObject(1, moodAdapter.encode(current_mood), Types.OTHER)
      previous_mood?.let { setObject(2, moodAdapter.encode(it), Types.OTHER) } ?: setNull(2, Types.OTHER)
      setInt(3, id)
      execute()
    }
  }

  @Throws(SQLException::class)
  override fun <Input : Any> updateMood(
    stream: Iterable<Input>,
    current_mood: (Input) -> Mood,
    previous_mood: (Input) -> Mood?,
    id: (Input) -> Int,
    batchSize: Int,
  ): IntArray {
    val sql = """
        |UPDATE users
        |SET
        |  current_mood = ?,
        |  previous_mood = ?
        |WHERE id = ?
        """.trimMargin()
    return driver.executeBatch(sql, stream, batchSize) { entry ->
      setObject(1, moodAdapter.encode(current_mood(entry)), Types.OTHER)
      previous_mood(entry)?.let { setObject(2, moodAdapter.encode(it), Types.OTHER) } ?: setNull(2, Types.OTHER)
      setInt(3, id(entry))
    }
  }

  @Throws(SQLException::class)
  override fun updateArrayColumns(
    past_moods: Array<Mood?>?,
    scores: Array<PositiveInteger?>?,
    id: Int,
  ) {
    val sql = """
        |UPDATE users
        |SET
        |  past_moods = ?,
        |  scores = ?
        |WHERE id = ?
        """.trimMargin()
    driver.execute(sql) {
      past_moods?.let { setArray(1, it.encodeToSqlArray(connection, "mood", moodAdapter)) } ?: setNull(1, Types.ARRAY)
      scores?.let { setArray(2, it.encodeToSqlArray(connection, "positive_integer", positiveIntegerAdapter)) } ?: setNull(2, Types.ARRAY)
      setInt(3, id)
      execute()
    }
  }

  @Throws(SQLException::class)
  override fun <Input : Any> updateArrayColumns(
    stream: Iterable<Input>,
    past_moods: (Input) -> Array<Mood?>?,
    scores: (Input) -> Array<PositiveInteger?>?,
    id: (Input) -> Int,
    batchSize: Int,
  ): IntArray {
    val sql = """
        |UPDATE users
        |SET
        |  past_moods = ?,
        |  scores = ?
        |WHERE id = ?
        """.trimMargin()
    return driver.executeBatch(sql, stream, batchSize) { entry ->
      past_moods(entry)?.let { setArray(1, it.encodeToSqlArray(connection, "mood", moodAdapter)) } ?: setNull(1, Types.ARRAY)
      scores(entry)?.let { setArray(2, it.encodeToSqlArray(connection, "positive_integer", positiveIntegerAdapter)) } ?: setNull(2, Types.ARRAY)
      setInt(3, id(entry))
    }
  }
}
