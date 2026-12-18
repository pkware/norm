package example.lake

import java.lang.IllegalArgumentException
import kotlin.String
import norm.ColumnAdapter
import org.springframework.stereotype.Component

@Component("example.lake.MoodAdapter")
public class MoodAdapter : ColumnAdapter<Mood, String> {
  override fun decode(databaseValue: String): Mood = when (databaseValue) {
    "calm" -> Mood.CALM
    "stormy" -> Mood.STORMY
    else -> throw IllegalArgumentException("Unknown Mood database value: " + databaseValue)
  }

  override fun encode(`value`: Mood): String = value.databaseValue
}
