// Port of the Are We Fast Yet benchmarks' collection library (benchmarks/Java/src/som), based
// on the SOM class library. Copyright (c) 2001-2016 see AUTHORS.md of
// https://github.com/smarr/are-we-fast-yet; MIT License, see ../LICENSE.
//
// As in the other ports, the benchmarks use these collections and not Scala's own. They are
// in one file because Scala's Vector, Set and List would make the names ambiguous across files.
package awfy.som

object Constants {
  final val INITIAL_SIZE = 10
}

final class NotImplemented extends RuntimeException

final class Random {
  private var seed = 74755

  def next(): Int = {
    seed = ((seed * 1309) + 13849) & 65535
    seed
  }
}

object Vector {
  def `with`[E](elem: E): Vector[E] = {
    val v = new Vector[E](1)
    v.append(elem)
    v
  }
}

class Vector[E](initialSize: Int) {
  private var storage: Array[AnyRef] = if (initialSize == 0) null else new Array[AnyRef](initialSize)
  private var firstIdx = 0
  private var lastIdx = 0

  def this() = this(0)

  def at(idx: Int): E =
    if (storage == null || idx >= storage.length) null.asInstanceOf[E]
    else storage(idx).asInstanceOf[E]

  def atPut(idx: Int, value: E): Unit = {
    if (storage == null) {
      storage = new Array[AnyRef](Math.max(idx + 1, Constants.INITIAL_SIZE))
    } else if (idx >= storage.length) {
      var newLength = storage.length
      while (newLength <= idx) {
        newLength *= 2
      }
      storage = java.util.Arrays.copyOf(storage, newLength)
    }
    storage(idx) = value.asInstanceOf[AnyRef]
    if (lastIdx < idx + 1) {
      lastIdx = idx + 1
    }
  }

  def append(elem: E): Unit = {
    if (storage == null) {
      storage = new Array[AnyRef](Constants.INITIAL_SIZE)
    } else if (lastIdx >= storage.length) {
      storage = java.util.Arrays.copyOf(storage, 2 * storage.length)
    }
    storage(lastIdx) = elem.asInstanceOf[AnyRef]
    lastIdx += 1
  }

  def isEmpty: Boolean = lastIdx == firstIdx

  def forEach(fn: E => Unit): Unit = {
    var i = firstIdx
    while (i < lastIdx) {
      fn(storage(i).asInstanceOf[E])
      i += 1
    }
  }

  def hasSome(fn: E => Boolean): Boolean = {
    var i = firstIdx
    while (i < lastIdx) {
      if (fn(storage(i).asInstanceOf[E])) {
        return true
      }
      i += 1
    }
    false
  }

  def getOne(fn: E => Boolean): E = {
    var i = firstIdx
    while (i < lastIdx) {
      val e = storage(i).asInstanceOf[E]
      if (fn(e)) {
        return e
      }
      i += 1
    }
    null.asInstanceOf[E]
  }

  def first(): E = if (isEmpty) null.asInstanceOf[E] else storage(firstIdx).asInstanceOf[E]

  def removeFirst(): E = {
    if (isEmpty) {
      return null.asInstanceOf[E]
    }
    firstIdx += 1
    storage(firstIdx - 1).asInstanceOf[E]
  }

  def remove(obj: E): Boolean = {
    if (storage == null || isEmpty) {
      return false
    }
    val newArray = new Array[AnyRef](capacity())
    var newLast = 0
    var found = false
    forEach { it =>
      if (it.asInstanceOf[AnyRef] eq obj.asInstanceOf[AnyRef]) {
        found = true
      } else {
        newArray(newLast) = it.asInstanceOf[AnyRef]
        newLast += 1
      }
    }
    storage = newArray
    lastIdx = newLast
    firstIdx = 0
    found
  }

  def removeAll(): Unit = {
    firstIdx = 0
    lastIdx = 0
    if (storage != null) {
      storage = new Array[AnyRef](storage.length)
    }
  }

  def size(): Int = lastIdx - firstIdx

  def capacity(): Int = if (storage == null) 0 else storage.length

  def sort(c: (E, E) => Int): Unit = {
    if (size() > 0) {
      sort(firstIdx, lastIdx - 1, c)
    }
  }

  private def sort(i: Int, j: Int, c: (E, E) => Int): Unit = {
    val n = j + 1 - i
    if (n <= 1) {
      return
    }
    var di = storage(i).asInstanceOf[E]
    var dj = storage(j).asInstanceOf[E]
    if (c(di, dj) > 0) {
      swap(storage, i, j)
      val tt = di
      di = dj
      dj = tt
    }
    if (n > 2) {
      val ij = (i + j) / 2
      var dij = storage(ij).asInstanceOf[E]
      if (c(di, dij) <= 0) {
        if (c(dij, dj) > 0) {
          swap(storage, j, ij)
          dij = dj
        }
      } else {
        swap(storage, i, ij)
        dij = di
      }
      if (n > 3) {
        var k = i
        var l = j - 1
        var continue = true
        while (continue) {
          while (k <= l && c(dij, storage(l).asInstanceOf[E]) <= 0) {
            l -= 1
          }
          k += 1
          while (k <= l && c(storage(k).asInstanceOf[E], dij) <= 0) {
            k += 1
          }
          if (k > l) {
            continue = false
          } else {
            swap(storage, k, l)
          }
        }
        sort(i, l, c)
        sort(k, j, c)
      }
    }
  }

  private def swap(storage2: Array[AnyRef], i: Int, j: Int): Unit = throw new NotImplemented
}

class Set[E](initialSize: Int) {
  private val items = new Vector[E](initialSize)

  def this() = this(Constants.INITIAL_SIZE)

  def size(): Int = items.size()
  def forEach(fn: E => Unit): Unit = items.forEach(fn)
  def hasSome(fn: E => Boolean): Boolean = items.hasSome(fn)
  def getOne(fn: E => Boolean): E = items.getOne(fn)

  def add(obj: E): Unit = {
    if (!contains(obj)) {
      items.append(obj)
    }
  }

  def collect[T](fn: E => T): Vector[T] = {
    val coll = new Vector[T]()
    forEach(e => coll.append(fn(e)))
    coll
  }

  def contains(obj: E): Boolean = hasSome(e => e == obj)

  def removeAll(): Unit = items.removeAll()
}

final class IdentitySet[E](initialSize: Int) extends Set[E](initialSize) {
  def this() = this(Constants.INITIAL_SIZE)

  override def contains(obj: E): Boolean = hasSome(e => e.asInstanceOf[AnyRef] eq obj.asInstanceOf[AnyRef])
}

trait CustomHash {
  def customHash(): Int
}

object Dictionary {
  final val INITIAL_CAPACITY = 16

  class Entry[K, V](val hash: Int, val key: K, var value: V, var next: Entry[K, V]) {
    def matches(hash: Int, key: K): Boolean = this.hash == hash && key == this.key
  }

  final class IdEntry[K, V](hash: Int, key: K, value: V, next: Entry[K, V]) extends Entry[K, V](hash, key, value, next) {
    override def matches(hash: Int, key: K): Boolean =
      this.hash == hash && (this.key.asInstanceOf[AnyRef] eq key.asInstanceOf[AnyRef])
  }

  private def hash[K <: CustomHash](key: K): Int = {
    if (key == null) {
      return 0
    }
    val hash = key.customHash()
    hash ^ hash >>> 16
  }
}

class Dictionary[K <: CustomHash, V](initialSize: Int) {
  import Dictionary.{Entry, hash}

  private var buckets = new Array[Entry[K, V]](initialSize)
  private var size_ = 0

  def this() = this(Dictionary.INITIAL_CAPACITY)

  def size(): Int = size_
  def isEmpty: Boolean = size_ == 0

  private def getBucketIdx(hash: Int): Int = (buckets.length - 1) & hash
  private def getBucket(hash: Int): Entry[K, V] = buckets(getBucketIdx(hash))

  def at(key: K): V = {
    val h = hash(key)
    var e = getBucket(h)
    while (e != null) {
      if (e.matches(h, key)) {
        return e.value
      }
      e = e.next
    }
    null.asInstanceOf[V]
  }

  def containsKey(key: K): Boolean = {
    val h = hash(key)
    var e = getBucket(h)
    while (e != null) {
      if (e.matches(h, key)) {
        return true
      }
      e = e.next
    }
    false
  }

  def atPut(key: K, value: V): Unit = {
    val h = hash(key)
    val i = getBucketIdx(h)
    val current = buckets(i)
    if (current == null) {
      buckets(i) = newEntry(key, value, h)
      size_ += 1
    } else {
      insertBucketEntry(key, value, h, current)
    }
    if (size_ > buckets.length) {
      resize()
    }
  }

  protected def newEntry(key: K, value: V, hash: Int): Entry[K, V] = new Entry(hash, key, value, null)

  private def insertBucketEntry(key: K, value: V, hash: Int, head: Entry[K, V]): Unit = {
    var current = head
    while (true) {
      if (current.matches(hash, key)) {
        current.value = value
        return
      }
      if (current.next == null) {
        size_ += 1
        current.next = newEntry(key, value, hash)
        return
      }
      current = current.next
    }
  }

  private def resize(): Unit = {
    val oldStorage = buckets
    buckets = new Array[Entry[K, V]](oldStorage.length * 2)
    transferEntries(oldStorage)
  }

  private def transferEntries(oldStorage: Array[Entry[K, V]]): Unit = {
    var i = 0
    while (i < oldStorage.length) {
      val current = oldStorage(i)
      if (current != null) {
        oldStorage(i) = null
        if (current.next == null) {
          buckets(current.hash & (buckets.length - 1)) = current
        } else {
          splitBucket(oldStorage, i, current)
        }
      }
      i += 1
    }
  }

  private def splitBucket(oldStorage: Array[Entry[K, V]], i: Int, head: Entry[K, V]): Unit = {
    var loHead: Entry[K, V] = null
    var loTail: Entry[K, V] = null
    var hiHead: Entry[K, V] = null
    var hiTail: Entry[K, V] = null
    var current = head
    while (current != null) {
      if ((current.hash & oldStorage.length) == 0) {
        if (loTail == null) {
          loHead = current
        } else {
          loTail.next = current
        }
        loTail = current
      } else {
        if (hiTail == null) {
          hiHead = current
        } else {
          hiTail.next = current
        }
        hiTail = current
      }
      current = current.next
    }
    if (loTail != null) {
      loTail.next = null
      buckets(i) = loHead
    }
    if (hiTail != null) {
      hiTail.next = null
      buckets(i + oldStorage.length) = hiHead
    }
  }

  def removeAll(): Unit = {
    buckets = new Array[Entry[K, V]](buckets.length)
    size_ = 0
  }

  def getKeys(): Vector[K] = {
    val keys = new Vector[K](size_)
    var i = 0
    while (i < buckets.length) {
      var current = buckets(i)
      while (current != null) {
        keys.append(current.key)
        current = current.next
      }
      i += 1
    }
    keys
  }

  def getValues(): Vector[V] = {
    val values = new Vector[V](size_)
    var i = 0
    while (i < buckets.length) {
      var current = buckets(i)
      while (current != null) {
        values.append(current.value)
        current = current.next
      }
      i += 1
    }
    values
  }
}

class IdentityDictionary[K <: CustomHash, V](initialSize: Int) extends Dictionary[K, V](initialSize) {
  def this() = this(Dictionary.INITIAL_CAPACITY)

  override protected def newEntry(key: K, value: V, hash: Int): Dictionary.Entry[K, V] =
    new Dictionary.IdEntry(hash, key, value, null)
}
