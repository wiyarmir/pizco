package es.wiyarmir.pizco.example.browser.storage

import org.w3c.dom.events.Event
import org.w3c.dom.events.EventTarget

external interface IDBFactory {
  fun open(name: String, version: Int): IDBOpenDBRequest

  fun deleteDatabase(name: String): IDBOpenDBRequest
}

external abstract class IDBRequest : EventTarget {
  val result: dynamic
  val error: dynamic
  var onsuccess: ((Event) -> Unit)?
  var onerror: ((Event) -> Unit)?
}

external abstract class IDBOpenDBRequest : IDBRequest {
  var onupgradeneeded: ((IDBVersionChangeEvent) -> Unit)?
  var onblocked: ((Event) -> Unit)?
}

external abstract class IDBVersionChangeEvent : Event {
  val oldVersion: Int
  val newVersion: Int?
}

external abstract class IDBDatabase : EventTarget {
  val name: String
  val version: Int

  fun createObjectStore(name: String, options: dynamic = definedExternally): IDBObjectStore

  fun transaction(storeNames: Array<String>, mode: String): IDBTransaction

  fun close()

  var onversionchange: ((Event) -> Unit)?
}

external abstract class IDBTransaction : EventTarget {
  val error: dynamic

  fun objectStore(name: String): IDBObjectStore

  fun abort()

  var oncomplete: ((Event) -> Unit)?
  var onabort: ((Event) -> Unit)?
  var onerror: ((Event) -> Unit)?
}

external interface IDBObjectStore {
  fun get(key: dynamic): IDBRequest

  fun getAll(): IDBRequest

  fun put(value: dynamic): IDBRequest

  fun add(value: dynamic): IDBRequest

  fun index(name: String): IDBIndex

  fun createIndex(name: String, keyPath: String, options: dynamic = definedExternally): IDBIndex
}

external interface IDBIndex {
  fun get(key: dynamic): IDBRequest
}

val indexedDb: IDBFactory
  get() = js("window.indexedDB").unsafeCast<IDBFactory>()

/** A plain JS object from the non-null pairs; a null value leaves the property absent. */
fun jsObject(vararg pairs: Pair<String, Any?>): dynamic {
  val o = js("({})")
  for ((k, v) in pairs) if (v != null) o[k] = v
  return o
}
