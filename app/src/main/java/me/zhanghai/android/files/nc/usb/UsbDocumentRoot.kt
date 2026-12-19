package me.zhanghai.android.files.nc.usb

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.compat.DocumentsContractCompat
import me.zhanghai.android.files.compat.createOpenDocumentTreeIntentCompat
import me.zhanghai.android.files.compat.isEmulatedCompat
import me.zhanghai.android.files.compat.isPrimaryCompat
import me.zhanghai.android.files.compat.pathCompat
import me.zhanghai.android.files.compat.uuidCompat
import me.zhanghai.android.files.file.DocumentTreeUri
import me.zhanghai.android.files.file.JavaFile
import me.zhanghai.android.files.file.takePersistablePermission
import me.zhanghai.android.files.navigation.NavigationItemListLiveData
import me.zhanghai.android.files.provider.document.createDocumentTreeRootPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.DocumentTree
import me.zhanghai.android.files.storage.StorageVolumeListLiveData
import me.zhanghai.android.files.storage.Storages
import me.zhanghai.android.files.util.isMounted
import me.zhanghai.android.files.util.supportsExternalStorageManager
import me.zhanghai.android.files.util.valueCompat

object UsbDocumentRoot {
    private const val MIME_TYPE_ROOT = "vnd.android.document/root"

    fun isDocumentRootUri(uri: Uri?): Boolean =
        uri != null && uri.scheme == ContentResolver.SCHEME_CONTENT &&
            uri.pathSegments.let { it.size == 2 && it[0] == "root" }

    fun isDocumentRootIntent(intent: Intent): Boolean =
        intent.action == Intent.ACTION_VIEW &&
            (intent.type == MIME_TYPE_ROOT ||
                (intent.type == null && isDocumentRootUri(intent.data)))

    fun extractRootId(rootUri: Uri): String? =
        runCatching { DocumentsContract.getRootId(rootUri) }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: rootUri.pathSegments.getOrNull(1)?.takeIf { it.isNotEmpty() }

    fun isDirectlyAccessible(storageVolume: StorageVolume): Boolean {
        val path = runCatching { storageVolume.pathCompat }.getOrNull() ?: return false
        if (path.startsWith("/mnt/media_rw/")) {
            return false
        }
        return JavaFile.canRead(path)
    }

    fun rootUriFor(storageVolume: StorageVolume): Uri? {
        val rootId = if (storageVolume.isEmulatedCompat) {
            DocumentsContractCompat.EXTERNAL_STORAGE_PRIMARY_EMULATED_ROOT_ID
        } else {
            storageVolume.uuidCompat ?: return null
        }
        return DocumentsContract.buildRootUri(
            DocumentsContractCompat.EXTERNAL_STORAGE_PROVIDER_AUTHORITY, rootId
        )
    }

    fun findPersistedTreeUri(rootUri: Uri): DocumentTreeUri? {
        val authority = rootUri.authority ?: return null
        val rootId = extractRootId(rootUri) ?: return null
        val expectedDocumentId = "$rootId:"
        return DocumentTreeUri.persistedUris.firstOrNull {
            it.value.authority == authority &&
                runCatching { it.documentId }.getOrNull() == expectedDocumentId
        }
    }

    fun findPersistedTreeUri(storageVolume: StorageVolume): DocumentTreeUri? =
        rootUriFor(storageVolume)?.let { findPersistedTreeUri(it) }

    fun findStorageVolume(rootUri: Uri): StorageVolume? {
        if (rootUri.authority != DocumentsContractCompat.EXTERNAL_STORAGE_PROVIDER_AUTHORITY) {
            return null
        }
        val rootId = extractRootId(rootUri) ?: return null
        return StorageVolumeListLiveData.valueCompat.firstOrNull {
            if (rootId == DocumentsContractCompat.EXTERNAL_STORAGE_PRIMARY_EMULATED_ROOT_ID) {
                it.isPrimaryCompat
            } else {
                it.uuidCompat == rootId
            }
        }
    }

    fun resolvePathImmediately(rootUri: Uri): Path? {
        findStorageVolume(rootUri)?.takeIf { it.isMounted && isDirectlyAccessible(it) }?.let {
            return Paths.get(it.pathCompat)
        }
        findPersistedTreeUri(rootUri)?.let { return it.value.createDocumentTreeRootPath() }
        return null
    }

    fun buildOpenDocumentTreeIntent(rootUri: Uri): Intent {
        findStorageVolume(rootUri)?.let { volume ->
            runCatching { volume.createOpenDocumentTreeIntentCompat() }.getOrNull()
        }?.let { return it }
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            putExtra(DocumentsContractCompat.EXTRA_INITIAL_URI, rootUri)
            putExtra(DocumentsContractCompat.EXTRA_SHOW_ADVANCED, true)
        }
    }

    fun persistAndRegisterTreeUri(treeUri: DocumentTreeUri, rootUri: Uri?) {
        treeUri.takePersistablePermission()
        val docId = runCatching { treeUri.documentId }.getOrNull()
        val isRootDocId = docId != null && docId.endsWith(":") &&
            docId.indexOf(':') == docId.lastIndex
        val rootId = if (isRootDocId) docId.removeSuffix(":").takeIf { it.isNotEmpty() } else null
        val isTrackedByVolumeList = Environment::class.supportsExternalStorageManager() &&
            treeUri.value.authority ==
                DocumentsContractCompat.EXTERNAL_STORAGE_PROVIDER_AUTHORITY &&
            rootId != null &&
            StorageVolumeListLiveData.valueCompat.any {
                !it.isPrimaryCompat && it.isMounted && it.uuidCompat == rootId
            }
        if (!isTrackedByVolumeList) {
            val exists = Settings.STORAGES.valueCompat
                .filterIsInstance<DocumentTree>()
                .any { it.uri == treeUri }
            if (!exists) {
                Storages.addOrReplace(DocumentTree(null, null, treeUri))
            }
        }
        NavigationItemListLiveData.refresh()
    }
}
