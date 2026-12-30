package com.cashu.me.wallet

/**
 * Reads the app's sources and names every store they write: preference files
 * and their keys, secrets, files and Keystore keys. A name is followed through
 * constants, locals, helper functions and parameters to where it is spelled out.
 *
 * [problems] lists what could not be named, and any storage API this class does
 * not know. Neither may be ignored: teach the scanner about them instead.
 */
internal class PersistentStoreScanner(sources: Map<String, String>) {
    val stores = sortedSetOf(compareBy(PersistentStore::kind, { it.preferenceFile.orEmpty() }, PersistentStore::name))
    val problems = mutableListOf<String>()

    private class Source(val path: String, val text: String) {
        val name = path.substringAfterLast('/')
    }

    private data class Name(val text: String, val isPrefix: Boolean = false)

    private val files = sources.map { (path, text) -> Source(path, text.withoutComments()) }

    init {
        files.forEach { file ->
            scanPreferenceFiles(file)
            scanFiles(file)
            calls("KeyGenParameterSpec.Builder", file).forEach { (offset, args) ->
                names(args.first(), file, offset).forEach { stores += PersistentStore.keystoreKey(it.text) }
            }
            if (file.name !in STORAGE_HELPERS) {
                UNKNOWN_API.findAll(file.text).forEach { problem(file, it.range.first, "unknown storage API ${it.value}") }
            }
        }
    }

    private fun scanPreferenceFiles(file: Source) {
        if (file.name in STORAGE_HELPERS) return
        val opened = calls("getSharedPreferences", file).map { (offset, args) -> offset to args[0] } +
            calls("DataStorePreferenceStore", file).map { (offset, args) -> offset to args[1] }
        val writes = PREFERENCE_WRITE.findAll(file.text).toList()
        if (opened.isEmpty()) {
            val received = if (PREFERENCE_TYPE.containsMatchIn(file.text)) writes.firstOrNull() else null
            (PREFERENCE_EDIT.find(file.text) ?: received)?.let {
                problem(file, it.range.first, "writes preferences it did not open")
            }
            return
        }
        val preferenceFiles = opened.flatMap { (offset, name) -> names(name, file, offset) }
        val keys = writes.flatMap { names(arguments(file.text, it.range.last + 1).first(), file, it.range.first) } +
            calls("putChanges", file).flatMap { (offset, args) -> propertyKeys(args.first(), file, offset) }
        preferenceFiles.forEach { preferenceFile ->
            stores += PersistentStore.preferenceFile(preferenceFile.text)
            keys.forEach { stores += PersistentStore.key(preferenceFile.text, it.text).copy(isPrefix = it.isPrefix) }
        }
    }

    /** An object that is stored one key for each property names the keys in its class. */
    private fun propertyKeys(serializer: String, file: Source, offset: Int): List<Name> {
        val type = SERIALIZER.matchEntire(serializer)?.groupValues?.get(1)
        val source = type?.let(::declaring)?.singleOrNull()
        val constructor = source?.let { Regex("""\bclass\s+$type\(""").find(it.text) }
        if (constructor == null) {
            problem(file, offset, "cannot find the class behind `$serializer`")
            return emptyList()
        }
        val at = constructor.range.last + 1
        return arguments(source.text, at, declaration = true).flatMap { property ->
            // Not stored: its class reads and writes it some other way, which the scan sees there.
            if (TRANSIENT.containsMatchIn(property)) return@flatMap emptyList()
            val key = SERIAL_NAME.find(property)?.groupValues?.get(1)
            if (key == null) problem(source, at, "stores `$property` without a key")
            key?.let { names(it, source, at) }.orEmpty()
        }
    }

    private fun scanFiles(file: Source) {
        calls("File", file).forEach { (offset, args) ->
            val derived = if (args.size == 1) PATH_AND_SUFFIX.matchEntire(args[0])?.groupValues?.get(1)
            else args[1].takeIf { args[0].endsWith("parentFile") }?.let(NAME_AND_SUFFIX::matchEntire)?.let { "\"${it.groupValues[1]}" }
            when {
                derived != null -> names(derived, file, offset).forEach {
                    stores += PersistentStore.derivedFile(it.text).copy(isPrefix = it.isPrefix)
                }
                args.size == 2 && (args[0].endsWith("parentFile") || args[0].endsWith("filesDir")) ->
                    names(args[1], file, offset).forEach { stores += PersistentStore.file(it.text).copy(isPrefix = it.isPrefix) }
                args.size == 2 && (isInsideAnother(args[0], file, offset) || args[1].matches(COPIED_NAME)) -> Unit
                else -> problem(file, offset, "cannot place the file `$args`")
            }
        }
        Regex("""\bfilesDir\b""").findAll(file.text).forEach { match ->
            val line = file.text.lineSequenceAround(match.range.first)
            if (!Regex("""File\([\w.]*filesDir,|filesDir: File|[A-Z]\w*\([\w.]*filesDir\)""").containsMatchIn(line)) {
                problem(file, match.range.first, "unknown use of filesDir")
            }
        }
    }

    private fun isInsideAnother(directory: String, file: Source, offset: Int, depth: Int = 0): Boolean {
        val value = value(directory, file, offset)?.second ?: return false
        return value.startsWith("File(") ||
            depth < MAX_DEPTH && isInsideAnother(value.takeWhile { it.isLetterOrDigit() }, file, offset, depth + 1)
    }

    private fun names(expression: String, file: Source, offset: Int): Set<Name> {
        unnamed = null
        return resolve(expression, file, offset, depth = 0)
            ?: emptySet<Name>().also { problem(file, offset, "cannot name the store `$expression` because of `$unnamed`") }
    }

    /** The innermost expression that [resolve] could not follow. */
    private var unnamed: String? = null

    /** Null when the expression does not lead to a name. */
    private fun resolve(expression: String, file: Source, offset: Int, depth: Int): Set<Name>? =
        follow(expression, file, offset, depth).also { if (it == null && unnamed == null) unnamed = expression }

    private fun follow(expression: String, file: Source, offset: Int, depth: Int): Set<Name>? {
        if (depth > MAX_DEPTH) return null
        val next = { text: String, source: Source, at: Int -> resolve(text, source, at, depth + 1) }
        LITERAL.matchEntire(expression)?.let { return literal(it.groupValues[1], file, offset, depth) }
        CONSTANT.matchEntire(expression)?.let { match ->
            val (owner, name) = match.destructured
            return declaring(owner).firstNotNullOfOrNull { source ->
                value(name, source, source.text.length)?.let { (at, text) -> next(text, source, at) }
            }
        }
        LIST.matchEntire(expression)?.let { list ->
            return arguments(list.groupValues[1], 0).flatMapTo(mutableSetOf()) { next(it, file, offset) ?: return null }
        }
        CALL.matchEntire(expression)?.let { match ->
            val (owner, name) = match.destructured
            return (if (owner.isEmpty()) listOf(file) else declaring(owner)).firstNotNullOfOrNull { source ->
                functionBody(name, source)?.let { (at, text) -> next(text, source, at) }
            }
        }
        if (!expression.matches(Regex("""\w+"""))) return null
        iterated(expression, file, offset)?.let { return next(it, file, offset) }

        val parameter = parameter(expression, file, offset)
        val value = value(expression, file, offset)
        if (value != null && (parameter == null || value.first > parameter.declaredAt)) {
            return next(value.second, file, value.first)
        }
        return parameter?.resolve(next)
    }

    private fun literal(text: String, file: Source, offset: Int, depth: Int): Set<Name>? {
        val known = StringBuilder()
        var rest = text
        while (true) {
            val template = TEMPLATE.find(rest) ?: return setOf(Name("$known$rest"))
            known.append(rest, 0, template.range.first)
            val name = resolve(template.groupValues.drop(1).first(String::isNotEmpty), file, offset, depth + 1)?.singleOrNull()
            known.append(name?.text.orEmpty())
            if (name == null || name.isPrefix) return if (known.isEmpty()) null else setOf(Name("$known", isPrefix = true))
            rest = rest.substring(template.range.last + 1)
        }
    }

    /** What the lambda around [offset] runs over, when [name] is its parameter. */
    private fun iterated(name: String, file: Source, offset: Int): String? =
        LAMBDA.findAll(file.text.substring(0, offset)).lastOrNull {
            it.groupValues[2].ifEmpty { "it" } == name && closing(file.text, it.range.last + 1) >= offset
        }?.groupValues?.get(1)

    /** Where a parameter gets its value: its default, and every caller. */
    private inner class Parameter(
        val declaredAt: Int,
        val name: String,
        val index: Int,
        val default: String?,
        val function: String,
        val file: Source,
        val callers: List<Source>,
    ) {
        fun resolve(next: (String, Source, Int) -> Set<Name>?): Set<Name>? {
            val found = mutableSetOf<Name>()
            default?.let { found += next(it, file, declaredAt) ?: return null }
            callers.forEach { caller ->
                // `save = storage::saveString` is called as `save(…)`.
                val references = Regex("""(?:(\w+)\s*=\s*)?[\w.]*::$function\b""").findAll(caller.text).toList()
                if (references.any { it.groupValues[1].isEmpty() }) return null
                val names = references.map { it.groupValues[1] } + function
                names.flatMap { calls(it, caller) }.forEach { (offset, args) ->
                    val named = args.firstOrNull { it.matches(Regex("""$name\s*=[^=][\s\S]*""")) }?.substringAfter('=')?.trim()
                    val argument = named ?: args.getOrNull(index)?.takeUnless { it.matches(NAMED_ARGUMENT) }
                    when {
                        argument != null -> found += next(argument, caller, offset) ?: return null
                        default == null -> return null
                    }
                }
            }
            return found
        }
    }

    private fun parameter(name: String, file: Source, before: Int): Parameter? =
        DECLARATION.findAll(file.text).filter { it.range.first < before }.mapNotNull { match ->
            val parameters = arguments(file.text, match.range.last + 1, declaration = true)
            val index = parameters.indexOfFirst { it.matches(Regex("""(?:\w+\s+)*$name\s*:[\s\S]*""")) }
            if (index < 0) return@mapNotNull null
            val isPrivate = file.text.substring(file.text.lastIndexOf('\n', match.range.first) + 1, match.range.first)
                .contains("private")
            Parameter(
                declaredAt = match.range.first,
                name = name,
                index = index,
                default = parameters[index].substringAfter(" = ", "").ifEmpty { null },
                function = match.groupValues.drop(1).first(String::isNotEmpty),
                file = file,
                callers = if (isPrivate) listOf(file) else files,
            )
        }.lastOrNull()

    /** The nearest `val name = …` above, or else the first one in the file. */
    private fun value(name: String, file: Source, before: Int): Pair<Int, String>? {
        val all = Regex("""\bva[lr]\s+$name\b(?::\s*[\w.<>?]+)?\s*(?:get\(\)\s*)?=\s*""").findAll(file.text).toList()
        val match = all.lastOrNull { it.range.first < before } ?: all.firstOrNull() ?: return null
        return match.range.first to expressionAt(file.text, match.range.last + 1)
    }

    /** What `fun name(…) = …` returns. */
    private fun functionBody(name: String, file: Source): Pair<Int, String>? {
        val match = Regex("""\bfun\s+$name\(""").find(file.text) ?: return null
        val afterParameters = closing(file.text, match.range.last + 1) + 1
        val equals = Regex("""\s*(?::\s*[\w.<>?]+)?\s*=\s*""").matchAt(file.text, afterParameters) ?: return null
        return match.range.last to expressionAt(file.text, equals.range.last + 1)
    }

    private fun declaring(type: String) = files.filter { Regex("""\b(?:object|class)\s+$type\b""").containsMatchIn(it.text) }

    private fun calls(function: String, file: Source): List<Pair<Int, List<String>>> =
        Regex("""(?<!\w)${Regex.escape(function)}(?:<[^()]*>)?\(""").findAll(file.text)
            .filterNot { DECLARES.containsMatchIn(file.text.substring(0, it.range.first).takeLast(80)) }
            .map { it.range.first to arguments(file.text, it.range.last + 1) }
            .toList()

    private fun problem(file: Source, offset: Int, what: String) {
        problems += "${file.path}:${file.text.substring(0, offset).count { it == '\n' } + 1}: $what"
    }

    private companion object {
        const val MAX_DEPTH = 8

        /** Move whole snapshots or wrap DataStore; their callers name the store. */
        val STORAGE_HELPERS = setOf("DataStorePreferenceStore.kt", "PreferenceSnapshot.kt")

        val PREFERENCE_WRITE = Regex("""\bput(?:String|Boolean|Int|Long|Float|StringSet)\(""")
        val SERIALIZER = Regex("""([A-Z]\w*)\.serializer\(\)""")
        val SERIAL_NAME = Regex("""@SerialName\(([^()]+)\)""")
        val TRANSIENT = Regex("""@Transient\b""")
        val PREFERENCE_EDIT = Regex("""\.edit\b\s*[({]""")
        val PREFERENCE_TYPE = Regex("""\b(?:SharedPreferences|DataStorePreferenceStore)\b""")
        val UNKNOWN_API = Regex(
            """\b(?:cacheDir|codeCacheDir|externalCacheDirs?|noBackupFilesDir|dataDir|obbDirs?|getDir|getExternalFilesDirs?|""" +
                """externalMediaDirs|getFileStreamPath|getExternalStorage\w*|kotlin\.io\.path|java\.nio\.file|""" +
                """openFileOutput|createTempFile|getDatabasePath|openOrCreateDatabase|SQLiteOpenHelper|Room|""" +
                """preferencesDataStore|dataStoreFile|preferencesDataStoreFile|\w*DataStoreFactory|""" +
                """EncryptedSharedPreferences|EncryptedFile|getDefaultSharedPreferences|getPreferences|""" +
                """MediaStore|AccountManager|BlockStore|CredentialManager)\b""",
        )

        val PATH_AND_SUFFIX = Regex("""[\w.]+\.(?:absolutePath|path)\s*\+\s*([\s\S]+)""")
        val NAME_AND_SUFFIX = Regex(""""\$(?:\w+|\{\w+\.name\})([\s\S]+)""")

        /** Copying a directory keeps the names in it. */
        val COPIED_NAME = Regex("""it\.name""")

        val LIST = Regex("""listOf\(([\s\S]*)\)""")
        val LAMBDA = Regex("""([\w.]+|listOf\([^()]*\))\.\w+\s*\{(?:\s*(\w+)\s*->)?""")
        val LITERAL = Regex(""""((?:[^"\\]|\\.)*)"""")
        val TEMPLATE = Regex("""\$(\w+)|\$\{([^{}]*)\}""")
        val CONSTANT = Regex("""([A-Z]\w*)\.(\w+)""")
        val CALL = Regex("""(?:([A-Z]\w*)\.)?(\w+)\([\s\S]*\)""")
        val NAMED_ARGUMENT = Regex("""\w+\s*=[^=][\s\S]*""")
        val DECLARATION = Regex(
            """\bfun\s+(?:<[^>]*>\s*)?(?:\w+\.)?(\w+)\(|\bclass\s+(\w+)(?:\s+(?:internal|private)\s+constructor)?\(""",
        )
        val DECLARES = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:\w+\.)?$|\bclass\s+$""")

        fun String.lineSequenceAround(offset: Int): String =
            substring(lastIndexOf('\n', offset) + 1, indexOf('\n', offset).let { if (it < 0) length else it })

        /** Index of the bracket that closes the one before [start]. */
        fun closing(text: String, start: Int): Int {
            var at = start
            walk(text, start) { index, _, depth -> at = index; depth >= 0 }
            return at
        }

        fun arguments(text: String, start: Int, declaration: Boolean = false): List<String> {
            val parts = mutableListOf(StringBuilder())
            var angles = 0
            walk(text, start) { index, char, depth ->
                if (depth < 0) return@walk false
                if (declaration && char == '<') angles++
                if (declaration && char == '>' && text[index - 1] != '-') angles--
                if (char == ',' && depth == 0 && angles == 0) parts += StringBuilder() else parts.last().append(char)
                true
            }
            return parts.map { it.trim().toString() }.filter(String::isNotEmpty)
        }

        /** From [start] to the end of its line, or of the brackets it is in. */
        fun expressionAt(text: String, start: Int): String {
            val expression = StringBuilder()
            walk(text, start) { _, char, depth ->
                if (depth < 0 || depth == 0 && (char == '\n' || char == ',')) return@walk false
                expression.append(char)
                true
            }
            return expression.trim().toString()
        }

        /** Visits characters with their bracket depth until [visit] returns false. Strings do not count. */
        private fun walk(text: String, start: Int, visit: (index: Int, char: Char, depth: Int) -> Boolean) {
            var depth = 0
            var inString = false
            var index = start
            while (index < text.length) {
                val char = text[index]
                if (char == '\\' && inString) {
                    if (!visit(index, char, depth) || !visit(index + 1, text[index + 1], depth)) return
                    index += 2
                    continue
                }
                if (char == '"') inString = !inString
                if (!inString && char in ")]}") depth--
                if (!visit(index, char, if (inString) maxOf(depth, 1) else depth)) return
                if (!inString && char in "([{") depth++
                index++
            }
        }

        private fun String.withoutComments(): String =
            Regex(""""{3}[\s\S]*?"{3}|"(?:[^"\\\n]|\\.)*"|'(?:[^'\\\n]|\\.)*'|//[^\n]*|/\*[\s\S]*?\*/""").replace(this) { match ->
                // Keep line numbers.
                if (match.value.startsWith("/")) match.value.filter { it == '\n' } else match.value
            }
    }
}
