package hyunh.artemis.proto

import com.google.protobuf.ByteString
import hyunh.artemis.core.Message
import hyunh.artemis.core.PreferencesFileInfo
import hyunh.artemis.core.PreferencesKind
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.SharedPreferenceEntry
import hyunh.artemis.core.SharedPreferenceValue

/** Converts the preferences inspector's messages to and from [PreferencesEnvelope], the area's single envelope field. */
internal object PreferencesCodec {
    fun encode(message: PreferencesMessage): PreferencesEnvelope = when (message) {
        is PreferencesMessage.ListRequest -> preferencesEnvelope {
            listRequest = preferencesListRequest { requestId = message.requestId }
        }
        is PreferencesMessage.Failed -> preferencesEnvelope {
            failed = preferencesFailed {
                requestId = message.requestId
                reason = message.reason
            }
        }
        is PreferencesMessage.FileList -> preferencesEnvelope {
            list = preferencesList {
                requestId = message.requestId
                files += message.files.map { file ->
                    preferencesFileInfo {
                        kind = file.kind.toProto()
                        name = file.name
                        sizeBytes = file.sizeBytes
                    }
                }
            }
        }
        is PreferencesMessage.FileRequest -> preferencesEnvelope {
            fileRequest = preferencesFileRequest {
                requestId = message.requestId
                kind = message.kind.toProto()
                name = message.name
            }
        }
        is PreferencesMessage.DataStoreFile -> preferencesEnvelope {
            dataStoreFile = dataStoreFile {
                requestId = message.requestId
                kind = message.kind.toProto()
                name = message.name
                sizeBytes = message.sizeBytesOnDevice
                content = ByteString.copyFrom(message.content)
                tooLarge = message.tooLarge
            }
        }
        is PreferencesMessage.SharedPreferencesFile -> preferencesEnvelope {
            sharedPreferencesFile = sharedPreferencesFile {
                requestId = message.requestId
                name = message.name
                entries += message.entries.map { it.toProto() }
                totalEntries = message.totalEntries
            }
        }
    }

    /** [Message.Unknown] for a payload this side does not know, added by a newer peer. */
    fun decode(envelope: PreferencesEnvelope): Message = when (envelope.payloadCase) {
        PreferencesEnvelope.PayloadCase.LIST_REQUEST -> PreferencesMessage.ListRequest(envelope.listRequest.requestId)
        PreferencesEnvelope.PayloadCase.FAILED -> with(envelope.failed) { PreferencesMessage.Failed(requestId, reason) }
        PreferencesEnvelope.PayloadCase.LIST -> with(envelope.list) {
            // A kind added by a newer peer cannot be shown, so it is left out.
            val known = filesList.mapNotNull { file ->
                file.kind.toDomain()?.let { PreferencesFileInfo(it, file.name, file.sizeBytes) }
            }
            PreferencesMessage.FileList(requestId, known)
        }
        PreferencesEnvelope.PayloadCase.FILE_REQUEST -> with(envelope.fileRequest) {
            kind.toDomain()?.let { PreferencesMessage.FileRequest(requestId, it, name) } ?: Message.Unknown
        }
        PreferencesEnvelope.PayloadCase.DATA_STORE_FILE -> with(envelope.dataStoreFile) {
            kind.toDomain()?.let {
                PreferencesMessage.DataStoreFile(requestId, it, name, sizeBytes, content.toByteArray(), tooLarge)
            } ?: Message.Unknown
        }
        PreferencesEnvelope.PayloadCase.SHARED_PREFERENCES_FILE -> with(envelope.sharedPreferencesFile) {
            PreferencesMessage.SharedPreferencesFile(requestId, name, entriesList.mapNotNull { it.toDomain() }, totalEntries)
        }
        PreferencesEnvelope.PayloadCase.PAYLOAD_NOT_SET, null -> Message.Unknown
    }

    private fun PreferencesKind.toProto(): hyunh.artemis.proto.PreferencesKind = when (this) {
        PreferencesKind.PreferencesDataStore -> hyunh.artemis.proto.PreferencesKind.PREFERENCES_DATA_STORE
        PreferencesKind.ProtoDataStore -> hyunh.artemis.proto.PreferencesKind.PROTO_DATA_STORE
        PreferencesKind.SharedPreferences -> hyunh.artemis.proto.PreferencesKind.SHARED_PREFERENCES
    }

    /** `null` for a kind this side does not know. */
    private fun hyunh.artemis.proto.PreferencesKind.toDomain(): PreferencesKind? = when (this) {
        hyunh.artemis.proto.PreferencesKind.PREFERENCES_DATA_STORE -> PreferencesKind.PreferencesDataStore
        hyunh.artemis.proto.PreferencesKind.PROTO_DATA_STORE -> PreferencesKind.ProtoDataStore
        hyunh.artemis.proto.PreferencesKind.SHARED_PREFERENCES -> PreferencesKind.SharedPreferences
        hyunh.artemis.proto.PreferencesKind.PREFERENCES_KIND_UNSPECIFIED,
        hyunh.artemis.proto.PreferencesKind.UNRECOGNIZED,
        -> null
    }

    private fun SharedPreferenceEntry.toProto() = sharedPreferenceEntry {
        key = this@toProto.key
        when (val v = value) {
            is SharedPreferenceValue.Text -> {
                stringValue = v.value
                v.originalBytes?.let { originalBytes = it }
            }
            is SharedPreferenceValue.IntValue -> intValue = v.value
            is SharedPreferenceValue.LongValue -> longValue = v.value
            is SharedPreferenceValue.FloatValue -> floatValue = v.value
            is SharedPreferenceValue.BooleanValue -> booleanValue = v.value
            is SharedPreferenceValue.StringSet -> {
                stringSetValue = stringSetValue { items += v.items }
                v.originalBytes?.let { originalBytes = it }
                v.originalItems?.let { originalItems = it }
            }
        }
    }

    /** `null` for a value type this side does not know. */
    private fun hyunh.artemis.proto.SharedPreferenceEntry.toDomain(): SharedPreferenceEntry? {
        val cutBytes = originalBytes.takeIf { it > 0 }
        val value = when (valueCase) {
            hyunh.artemis.proto.SharedPreferenceEntry.ValueCase.STRING_VALUE -> SharedPreferenceValue.Text(stringValue, cutBytes)
            hyunh.artemis.proto.SharedPreferenceEntry.ValueCase.INT_VALUE -> SharedPreferenceValue.IntValue(intValue)
            hyunh.artemis.proto.SharedPreferenceEntry.ValueCase.LONG_VALUE -> SharedPreferenceValue.LongValue(longValue)
            hyunh.artemis.proto.SharedPreferenceEntry.ValueCase.FLOAT_VALUE -> SharedPreferenceValue.FloatValue(floatValue)
            hyunh.artemis.proto.SharedPreferenceEntry.ValueCase.BOOLEAN_VALUE -> SharedPreferenceValue.BooleanValue(booleanValue)
            hyunh.artemis.proto.SharedPreferenceEntry.ValueCase.STRING_SET_VALUE ->
                SharedPreferenceValue.StringSet(stringSetValue.itemsList, cutBytes, originalItems.takeIf { it > 0 })
            hyunh.artemis.proto.SharedPreferenceEntry.ValueCase.VALUE_NOT_SET, null -> return null
        }
        return SharedPreferenceEntry(key, value)
    }
}
