package app.hihu.state

import android.icu.text.Transliterator
import android.util.Log
import com.atilika.kuromoji.dict.CharacterDefinitions
import com.atilika.kuromoji.dict.ConnectionCosts
import com.atilika.kuromoji.dict.InsertedDictionary
import com.atilika.kuromoji.dict.TokenInfoDictionary
import com.atilika.kuromoji.dict.UnknownDictionary
import com.atilika.kuromoji.ipadic.Token
import com.atilika.kuromoji.ipadic.Tokenizer
import com.atilika.kuromoji.trie.DoubleArrayTrie
import com.atilika.kuromoji.util.ResourceResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.lang.ref.SoftReference
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Writes Japanese lines in Latin letters word by word, kanji included, with Kuromoji and its IPADIC
 * dictionary. The dictionary is not in the app: it is Kuromoji's own kuromoji-ipadic jar from Maven
 * Central, fetched once by [prepare] into [dir], checked against its known SHA-256 and read from
 * there. Until it is, [reader] gives null. The tokenizer holds about 45 MB while loaded, so it is
 * kept only softly and loaded again when memory took it; a phone with too little memory for it
 * goes without it until the app starts again.
 */
class JapaneseReadings(private val dir: File) {
    private val jar = File(dir, JAR_NAME)
    private val fetching = Mutex()
    private var held: SoftReference<Tokenizer>? = null
    @Volatile private var tooBig = false
    private val katakana by lazy { Transliterator.getInstance(KANA_TO_LATIN) }

    /** Whether the dictionary is on the phone and can be loaded, so [reader] can work. */
    val ready: Boolean get() = !tooBig && fetched

    private val fetched: Boolean get() = jar.length() == JAR_SIZE

    /**
     * Fetches the dictionary unless it is here already; true once it is. Only one fetch runs at a
     * time; a failed one leaves nothing behind and is tried again on the next call.
     */
    suspend fun prepare(): Boolean = fetching.withLock {
        if (fetched) return@withLock true
        withContext(Dispatchers.IO) {
            val part = File(dir, "$JAR_NAME.part")
            try {
                dir.mkdirs()
                fetch(part)
                check(part.renameTo(jar)) { "cannot move the dictionary into place" }
                Log.i(TAG, "lyrics: japanese dictionary fetched")
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "lyrics: cannot fetch the japanese dictionary", e)
                false
            } finally {
                part.delete()
            }
        }
    }

    private fun fetch(into: File) {
        val connection = URL(JAR_URL).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) { "HTTP ${connection.responseCode}" }
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            connection.inputStream.use { input ->
                into.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        check(total <= JAR_SIZE) { "the dictionary is larger than expected" }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                }
            }
            check(total == JAR_SIZE) { "the dictionary came incomplete" }
            val sum = digest.digest().joinToString("") { "%02x".format(it) }
            check(sum == JAR_SHA256) { "the dictionary is not the expected file" }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Writes lines in Latin letters, the way they are read, with spaces between words; null while
     * the dictionary is not here or cannot be loaded. The reader holds the dictionary for as long
     * as it is kept. Slow on first use, as the dictionary loads; call off the main thread.
     */
    fun reader(): ((String) -> String)? {
        val tokenizer = tokenizer() ?: return null
        return { line -> latin(tokenizer, line) }
    }

    private fun latin(tokenizer: Tokenizer, line: String): String {
        // Read whole, so a small ッ before the next word's sound doubles it (dakedatta, not dakeda~tsuta).
        val said = StringBuilder()
        for (token in tokenizer.tokenize(line)) {
            val part = when (token.partOfSpeechLevel1 == SYMBOL || token.surface.isBlank()) {
                true -> token.surface
                false -> reading(token)
            }
            // An opening bracket stands apart from the word before it, like a word.
            val joins = joinsPrevious(token) && token.surface.firstOrNull() !in OPENING
            val spaced = said.isNotEmpty() && !joins && !said.endsWith(' ') && said.last() !in OPENING
            if (spaced) said.append(' ')
            said.append(part.trim())
        }
        // An ICU transliterator is not safe to share between threads, and two songs can be read at once.
        val latin = synchronized(katakana) { katakana.transliterate(said.toString()) }
        return latin.replace(Regex(" +"), " ").trim()
    }

    /**
     * How [token] is said, in katakana: its pronunciation, so は reads wa and を o; the reading of a
     * word from [CORRECTIONS], which has no pronunciation; its surface when unknown.
     */
    private fun reading(token: Token): String {
        val said = listOf(token.pronunciation, token.reading).firstOrNull { !it.isNullOrEmpty() && it != "*" } ?: token.surface
        return said.replace('ヲ', 'オ')
    }

    /** Whether [token] is written onto the word before it: endings, auxiliaries, helper verbs, て and punctuation. */
    private fun joinsPrevious(token: Token): Boolean =
        token.partOfSpeechLevel1 == AUXILIARY ||
            token.partOfSpeechLevel1 == SYMBOL ||
            token.partOfSpeechLevel2 == SUFFIX ||
            // A helper verb or adjective (te iru, te shimau), but not a noun like こと, which stands apart.
            (token.partOfSpeechLevel2 == DEPENDENT && token.partOfSpeechLevel1 != NOUN) ||
            (token.partOfSpeechLevel2 == CONJUNCTIVE && token.surface in JOINING_PARTICLES)

    @Synchronized
    private fun tokenizer(): Tokenizer? {
        held?.get()?.let { return it }
        if (!ready) return null
        return try {
            val builder = FileTokenizer(jar)
            builder.userDictionary(ByteArrayInputStream(CORRECTIONS.joinToString("\n").toByteArray()))
            builder.build().also { held = SoftReference(it) }
        } catch (e: OutOfMemoryError) {
            // The file is fine; this phone cannot hold it now. Kept, and tried in the next run.
            Log.w(TAG, "lyrics: not enough memory for the japanese dictionary")
            tooBig = true
            null
        } catch (e: Exception) {
            // A damaged file is fetched again next time.
            Log.w(TAG, "lyrics: cannot load the japanese dictionary", e)
            jar.delete()
            null
        }
    }

    /** Kuromoji's IPADIC tokenizer, reading its dictionary from the fetched jar rather than from the app. */
    private class FileTokenizer(private val jar: File) : Tokenizer.Builder() {
        override fun loadDictionaries() {
            ZipFile(jar).use { zip ->
                penalties = ArrayList()
                resolver = ResourceResolver { name ->
                    val entry = zip.getEntry(DICTIONARY_PATH + name) ?: error("no $name in the dictionary")
                    zip.getInputStream(entry)
                }
                doubleArrayTrie = DoubleArrayTrie.newInstance(resolver)
                connectionCosts = ConnectionCosts.newInstance(resolver)
                tokenInfoDictionary = TokenInfoDictionary.newInstance(resolver)
                characterDefinitions = CharacterDefinitions.newInstance(resolver)
                unknownDictionary = UnknownDictionary.newInstance(resolver, characterDefinitions, totalFeatures)
                insertedDictionary = InsertedDictionary(totalFeatures)
            }
        }
    }

    private companion object {
        const val TAG = "Hihu"
        const val JAR_NAME = "kuromoji-ipadic-0.9.0.jar"
        const val JAR_URL = "https://repo1.maven.org/maven2/com/atilika/kuromoji/kuromoji-ipadic/0.9.0/$JAR_NAME"
        const val JAR_SIZE = 13_343_016L
        const val JAR_SHA256 = "24909fd751c0b439f7af5131b080eb65bc85062f0c4977ca4a71c76abe74e0b6"
        const val DICTIONARY_PATH = "com/atilika/kuromoji/ipadic/"
        const val TIMEOUT_MS = 30_000
        const val BUFFER_BYTES = 64 * 1024
        const val KANA_TO_LATIN = "Katakana-Latin; Hiragana-Latin"
        const val SYMBOL = "記号"
        const val AUXILIARY = "助動詞"
        const val SUFFIX = "接尾"
        const val DEPENDENT = "非自立"
        const val NOUN = "名詞"
        const val CONJUNCTIVE = "接続助詞"
        val JOINING_PARTICLES = setOf("て", "で", "ば")
        /**
         * Words IPADIC reads wrong in lyrics, as Kuromoji's user dictionary takes them: written,
         * split, read, part of speech. Most are numbers with a counter it reads apart (一人 as ichi
         * nin). An entry wins over the dictionary wherever it is written, so a longer word holding
         * one, like 一人ぼっち, comes in whole too.
         */
        val CORRECTIONS = listOf(
            "一人,一人,ヒトリ,名詞",
            "一人ぼっち,一人ぼっち,ヒトリボッチ,名詞",
            "第一人者,第一人者,ダイイチニンシャ,名詞",
            "二人,二人,フタリ,名詞",
            "二人ぼっち,二人ぼっち,フタリボッチ,名詞",
            "三人,三人,サンニン,名詞",
            "一日,一日,イチニチ,名詞",
            "一日中,一日中,イチニチジュー,名詞",
            "一度,一度,イチド,名詞",
            "何度,何度,ナンド,名詞",
            "何でも,何でも,ナンデモ,名詞",
            "二十歳,二十歳,ハタチ,名詞",
            "明後日,明後日,アサッテ,名詞",
            "百合,百合,ユリ,名詞",
            "貴女,貴女,アナタ,名詞",
            "其処,其処,ソコ,名詞",
            "僕等,僕等,ボクラ,名詞",
            "雨音,雨音,アマオト,名詞",
        )

        /** Brackets after which no space comes. */
        val OPENING = setOf('「', '『', '（', '(', '“', '【', '〈', '《')
    }
}
