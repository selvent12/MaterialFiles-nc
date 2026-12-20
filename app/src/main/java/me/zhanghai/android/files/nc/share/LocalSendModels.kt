package me.zhanghai.android.files.nc.share

import org.json.JSONObject
import java.net.InetAddress
import java.util.Locale

const val LOCALSEND_PROTOCOL_VERSION = "2.1"
const val LOCALSEND_DEFAULT_PORT = 53317
const val LOCALSEND_MULTICAST_GROUP = "224.0.0.167"

data class LocalSendDeviceInfo(
    val alias: String,
    val version: String = LOCALSEND_PROTOCOL_VERSION,
    val deviceModel: String?,
    val deviceType: String, // "mobile" | "desktop" | "web" | "headless" | "server"
    val fingerprint: String,
    val port: Int,
    val protocol: String = "https",
    val download: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("alias", alias)
        put("version", version)
        if (deviceModel != null) {
            put("deviceModel", deviceModel)
        } else {
            put("deviceModel", JSONObject.NULL)
        }
        put("deviceType", deviceType)
        put("fingerprint", fingerprint)
        put("port", port)
        put("protocol", protocol)
        put("download", download)
    }

    fun toAnnouncementJson(announce: Boolean): JSONObject = toJson().apply {
        put("announce", announce)
        put("announcement", announce)
    }

    companion object {
        fun isAnnouncement(json: JSONObject): Boolean =
            json.optBoolean("announce", false) || json.optBoolean("announcement", false)

        fun fromJson(json: JSONObject): LocalSendDeviceInfo? {
            val alias = json.optString("alias", "").trim()
            val fingerprint = json.optString("fingerprint", "").trim()
            val port = json.optInt("port", -1)
            if (alias.isEmpty() || fingerprint.isEmpty() || port !in 1..65535) {
                return null
            }
            val version = json.optString("version", LOCALSEND_PROTOCOL_VERSION)
                .trim()
                .ifEmpty { LOCALSEND_PROTOCOL_VERSION }
            val deviceModel = if (json.isNull("deviceModel")) {
                null
            } else {
                json.optString("deviceModel", "").trim().takeIf { it.isNotEmpty() }
            }
            val deviceType = json.optString("deviceType", "mobile")
                .trim()
                .lowercase(Locale.ROOT)
                .ifEmpty { "mobile" }
            val protocol = json.optString("protocol", "https")
                .trim()
                .lowercase(Locale.ROOT)
                .let { if (it == "http" || it == "https") it else "https" }
            val download = json.optBoolean("download", false)
            return LocalSendDeviceInfo(
                alias = alias,
                version = version,
                deviceModel = deviceModel,
                deviceType = deviceType,
                fingerprint = fingerprint,
                port = port,
                protocol = protocol,
                download = download
            )
        }
    }
}

data class LocalSendPeer(
    val info: LocalSendDeviceInfo,
    val address: InetAddress,
    val lastSeenMillis: Long = System.currentTimeMillis()
) {
    val hostAddress: String get() = address.hostAddress ?: ""
    val key: String get() = "${info.fingerprint}@${hostAddress}:${info.port}"
}

data class LocalSendFileMetadata(
    val id: String,
    val fileName: String,
    val size: Long,
    val fileType: String,
    val sha256: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("fileName", fileName)
        put("size", size)
        put("fileType", fileType)
        if (sha256 != null) {
            put("sha256", sha256)
        }
    }

    companion object {
        fun fromJson(idFallback: String, json: JSONObject): LocalSendFileMetadata? {
            val id = json.optString("id", idFallback).trim().ifEmpty { idFallback }
            val fileName = json.optString("fileName", "")
            val size = json.optLong("size", -1L)
            if (id.isEmpty() || fileName.isEmpty() || size < 0L) {
                return null
            }
            val fileType = json.optString("fileType", "application/octet-stream")
                .trim()
                .ifEmpty { "application/octet-stream" }
            val sha256 = if (json.isNull("sha256")) {
                null
            } else {
                json.optString("sha256", "").trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
            }
            return LocalSendFileMetadata(
                id = id,
                fileName = fileName,
                size = size,
                fileType = fileType,
                sha256 = sha256
            )
        }
    }
}

data class PrepareUploadRequest(
    val info: LocalSendDeviceInfo,
    val files: Map<String, LocalSendFileMetadata>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("info", info.toJson())
        val filesJson = JSONObject()
        for ((id, meta) in files) {
            filesJson.put(id, meta.toJson())
        }
        put("files", filesJson)
    }

    companion object {
        fun fromJson(json: JSONObject): PrepareUploadRequest? {
            val infoJson = json.optJSONObject("info") ?: return null
            val info = LocalSendDeviceInfo.fromJson(infoJson) ?: return null
            val filesJson = json.optJSONObject("files") ?: return null
            val files = LinkedHashMap<String, LocalSendFileMetadata>()
            val keys = filesJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val fileObj = filesJson.optJSONObject(key) ?: return null
                val meta = LocalSendFileMetadata.fromJson(key, fileObj) ?: return null
                files[key] = meta
            }
            return PrepareUploadRequest(info = info, files = files)
        }
    }
}

data class PrepareUploadResponse(
    val sessionId: String,
    val files: Map<String, String> // fileId -> token
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("sessionId", sessionId)
        val filesJson = JSONObject()
        for ((fileId, token) in files) {
            filesJson.put(fileId, token)
        }
        put("files", filesJson)
    }

    companion object {
        fun fromJson(json: JSONObject): PrepareUploadResponse? {
            val sessionId = json.optString("sessionId", "").trim()
            if (sessionId.isEmpty()) {
                return null
            }
            val filesJson = json.optJSONObject("files") ?: JSONObject()
            val files = LinkedHashMap<String, String>()
            val keys = filesJson.keys()
            while (keys.hasNext()) {
                val fileId = keys.next()
                val token = filesJson.optString(fileId, "")
                if (token.isNotEmpty()) {
                    files[fileId] = token
                }
            }
            return PrepareUploadResponse(sessionId = sessionId, files = files)
        }
    }
}
