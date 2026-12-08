package cz.soukr.lrrenamer

interface KeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun keys(): Set<String>
}

class MemoryStore : KeyValueStore {
    private val m = linkedMapOf<String, String>()
    override fun get(key: String) = m[key]
    override fun put(key: String, value: String) { m[key] = value }
    override fun keys() = m.keys.toSet()
}

/** Pamatuje si, jaký slug patří ke kterému modelu fotoaparátu. */
class SlugStore(private val store: KeyValueStore) {

    /** Model → slug ve tvaru, v jakém ho píše EXIF (po [Slug.normalize]). */
    fun slugFor(model: String?): String? {
        val key = key(model) ?: return null
        return store.get(PREFIX + key) ?: DEFAULTS[key]
    }

    fun remember(model: String, slug: String) {
        val k = key(model) ?: return
        val s = Slug.normalize(slug) ?: return
        store.put(PREFIX + k, s)
    }

    /** Dosud použité slugy (pro nabídku). */
    fun knownSlugs(): List<String> =
        (DEFAULTS.values + store.keys().filter { it.startsWith(PREFIX) }.mapNotNull { store.get(it) })
            .distinct().sorted()

    private fun key(model: String?): String? = model?.let { Slug.normalize(it) }

    companion object {
        private const val PREFIX = "slug:"
        val DEFAULTS = mapOf(
            "ilce-7cm2" to "a7c",
            "ilce-7c" to "a7c",
            "x100f" to "x100f",
            "nikon-d90" to "d90",
            "nikon-d750" to "d750",
            "canon-powershot-g9" to "g9",
        )
    }
}
