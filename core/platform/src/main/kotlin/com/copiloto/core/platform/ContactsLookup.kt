package com.copiloto.core.platform

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.provider.ContactsContract
import com.copiloto.core.domain.ContactSuggestion
import com.copiloto.core.domain.ContactSuggestionFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Fuente desacoplada de sugerencias de contactos para poder simularla en tests. */
interface ContactsLookup {
    suspend fun search(
        query: String,
        limit: Int = ContactSuggestionFilter.DEFAULT_LIMIT,
    ): List<ContactSuggestion>
}

/**
 * Autocompletado local sobre `ContactsContract`. Todo el acceso a `ContentResolver` se hace
 * en IO, con `Cursor.use`, comprobación de permiso y captura de `SecurityException`.
 * Nunca registra nombres, teléfonos ni la consulta del usuario.
 */
class AndroidContactsLookup(
    context: Context,
) : ContactsLookup {
    private val appContext = context.applicationContext
    private val contentResolver: ContentResolver = appContext.contentResolver

    override suspend fun search(query: String, limit: Int): List<ContactSuggestion> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext emptyList()
        if (!PermissionUtils.hasReadContacts(appContext)) return@withContext emptyList()
        try {
            ContactSuggestionFilter.rank(trimmed, loadCandidates(), limit)
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    private fun loadCandidates(): List<ContactSuggestion> {
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL,
            ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
        )
        val byContact = LinkedHashMap<String, ContactSuggestion>()
        contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC",
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
            val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numberIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
            val typeIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
            val labelIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)
            val lookupIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY)
            while (cursor.moveToNext()) {
                val id = if (cursor.isNull(idIdx)) "" else cursor.getString(idIdx)?.trim().orEmpty()
                val name = if (cursor.isNull(nameIdx)) "" else cursor.getString(nameIdx)?.trim().orEmpty()
                if (name.isEmpty()) continue
                val key = id.ifEmpty { name.lowercase() }
                if (byContact.containsKey(key)) continue
                val phone = if (cursor.isNull(numberIdx)) null else cursor.getString(numberIdx)?.trim()?.takeIf { it.isNotEmpty() }
                val customLabel = if (labelIdx >= 0 && !cursor.isNull(labelIdx)) cursor.getString(labelIdx) else null
                val lookupKey = if (lookupIdx >= 0 && !cursor.isNull(lookupIdx)) cursor.getString(lookupIdx)?.trim()?.takeIf { it.isNotEmpty() } else null
                val phoneLabel = if (typeIdx >= 0 && !cursor.isNull(typeIdx)) {
                    runCatching {
                        ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                            appContext.resources,
                            cursor.getInt(typeIdx),
                            customLabel,
                        ).toString()
                    }.getOrNull()
                } else {
                    null
                }
                byContact[key] = ContactSuggestion(
                    contactId = id,
                    displayName = name,
                    phone = phone,
                    phoneLabel = phoneLabel,
                    lookupKey = lookupKey,
                )
            }
        }
        return byContact.values.toList()
    }
}
