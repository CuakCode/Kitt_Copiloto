package com.copiloto.core.platform

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.provider.ContactsContract
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.AppLogger
import com.copiloto.core.domain.ContactAlias
import com.copiloto.core.domain.ContactAliasRoute
import com.copiloto.core.domain.ContactCandidate
import com.copiloto.core.domain.ContactMatcher
import com.copiloto.core.domain.ResolvedContactInfo
import com.copiloto.core.domain.route
import com.copiloto.core.domain.SpanishPhoneticNormalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Resuelve un nombre hablado a un contacto real de `ContactsContract`.
 * Acepta números directos (>= 5 dígitos) y aplica [ContactMatcher] con alias personales.
 */
class ContactResolver(
    context: Context,
    private val logger: AppLogger,
    private val matcher: ContactMatcher = ContactMatcher(),
) {
    private val contentResolver: ContentResolver = context.applicationContext.contentResolver
    private val appContext = context.applicationContext

    suspend fun resolve(
        query: String,
        aliases: Map<String, String>,
    ): AppResult<ResolvedContactInfo> = resolve(
        query = query,
        aliases = aliases.map { (alias, target) ->
            ContactAlias(
                aliasNorm = SpanishPhoneticNormalizer.normalizeText(alias),
                targetNorm = SpanishPhoneticNormalizer.normalizeText(target),
                targetDisplay = target,
            )
        },
    )

    suspend fun resolve(
        query: String,
        aliases: List<ContactAlias> = emptyList(),
    ): AppResult<ResolvedContactInfo> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext AppResult.Failure(AppError.InvalidInput("Nombre de contacto vacío"))
        val digits = trimmed.filter { it.isDigit() || it == '+' }
        if (digits.length >= 5 && trimmed.all { it.isDigit() || it in " +-()." }) {
            return@withContext AppResult.Success(ResolvedContactInfo(trimmed, digits))
        }
        val alias = matcher.findAlias(trimmed, aliases)
        if (alias != null) {
            when (val route = alias.route()) {
                is ContactAliasRoute.DirectPhone -> {
                    logMatch(trimmed, route.displayName, route.phone, if (alias.lookupKey != null) 1.0 else 0.99)
                    return@withContext AppResult.Success(ResolvedContactInfo(route.displayName, route.phone))
                }
                is ContactAliasRoute.DirectLookupKey -> {
                    if (!PermissionUtils.hasReadContacts(appContext)) {
                        return@withContext AppResult.Failure(AppError.Permission(Manifest.permission.READ_CONTACTS))
                    }
                    val resolved = try {
                        resolveByLookupKey(route.lookupKey, route.displayName)
                    } catch (e: SecurityException) {
                        logger.warn("CONTACTS", "PERMISSION_REVOKED", "Permiso de contactos revocado en caliente: ${e.message}")
                        return@withContext AppResult.Failure(AppError.Permission(Manifest.permission.READ_CONTACTS))
                    } ?: return@withContext AppResult.Failure(
                        AppError.NotFound("No encontré el contacto vinculado al alias en la agenda"),
                    )
                    logMatch(trimmed, resolved.displayName, resolved.phoneNumber, 0.99)
                    return@withContext AppResult.Success(resolved)
                }
                is ContactAliasRoute.ByDisplayName -> Unit
            }
        }
        if (!PermissionUtils.hasReadContacts(appContext)) {
            return@withContext AppResult.Failure(AppError.Permission(Manifest.permission.READ_CONTACTS))
        }
        val candidates = try {
            loadCandidates()
        } catch (e: SecurityException) {
            logger.warn("CONTACTS", "PERMISSION_REVOKED", "Permiso de contactos revocado en caliente: ${e.message}")
            return@withContext AppResult.Failure(AppError.Permission(Manifest.permission.READ_CONTACTS))
        }
        val match = matcher.match(trimmed, candidates, aliases)
            ?: return@withContext AppResult.Failure(AppError.NotFound("No encontré ese contacto en la agenda"))
        val phone = match.candidate.phones.firstOrNull()
            ?: return@withContext AppResult.Failure(AppError.NotFound("El contacto no tiene número de teléfono"))
        logMatch(trimmed, match.candidate.displayName, phone, match.score)
        AppResult.Success(ResolvedContactInfo(match.candidate.displayName, phone))
    }

    private fun logMatch(query: String, displayName: String, phone: String, score: Double) {
        logger.debug(
            "CONTACTS",
            "MATCH",
            "Contacto resuelto",
            metrics = mapOf("score" to score),
            pii = mapOf("query" to query, "contact" to displayName, "phone" to phone),
        )
    }

    private fun resolveByLookupKey(lookupKey: String, fallbackName: String): ResolvedContactInfo? {
        var displayName = fallbackName
        val lookupUri = ContactsContract.Contacts.CONTENT_LOOKUP_URI.buildUpon()
            .appendPath(lookupKey)
            .build()
        contentResolver.query(
            lookupUri,
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME)
                if (idx >= 0 && !cursor.isNull(idx)) {
                    cursor.getString(idx)?.trim()?.takeIf { it.isNotEmpty() }?.let { displayName = it }
                }
            }
        }
        val number = contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY} = ?",
            arrayOf(lookupKey),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                cursor.getString(0)?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        } ?: return null
        return ResolvedContactInfo(displayName, number)
    }

    private fun loadCandidates(): List<ContactCandidate> {
        val names = HashMap<String, String>()
        val phones = LinkedHashMap<String, MutableList<String>>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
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
            while (cursor.moveToNext()) {
                val id = cursor.getString(idIdx) ?: continue
                val name = cursor.getString(nameIdx)?.trim().orEmpty()
                val number = cursor.getString(numberIdx)?.trim().orEmpty()
                if (name.isEmpty() || number.isEmpty()) continue
                names.putIfAbsent(id, name)
                val list = phones.getOrPut(id) { ArrayList(1) }
                if (!list.contains(number)) list.add(number)
            }
        }
        return phones.map { (id, numbers) -> ContactCandidate(id, names[id].orEmpty(), numbers) }
    }
}
