package br.com.babaeletronica.monitor

import org.json.JSONArray
import org.json.JSONObject

/** JSONObject que preserva valores nulos também no Android (via JSONObject.NULL). */
fun jsonObject(vararg pairs: Pair<String, Any?>): JSONObject {
  val obj = JSONObject()
  for ((key, value) in pairs) obj.put(key, value ?: JSONObject.NULL)
  return obj
}

fun jsonArray(items: Iterable<Any?>): JSONArray {
  val array = JSONArray()
  for (item in items) array.put(item ?: JSONObject.NULL)
  return array
}

fun jsonText(value: Any?): String = when (value) {
  null -> "null"
  is JSONObject -> value.toString()
  is JSONArray -> value.toString()
  is String -> JSONObject.quote(value)
  is Number, is Boolean -> value.toString()
  else -> JSONObject.quote(value.toString())
}
