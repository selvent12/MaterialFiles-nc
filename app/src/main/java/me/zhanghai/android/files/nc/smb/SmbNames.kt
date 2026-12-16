/*
 * nc fork: default name of an SMB server in the drawer.
 */

package me.zhanghai.android.files.nc.smb

import me.zhanghai.android.files.provider.smb.client.Authority

/**
 * The default name of an SMB server is its address (and folder), without the user name that
 * upstream puts in front ("user@192.168.1.10").
 */
object SmbNames {
    fun defaultName(host: String, port: Int, path: String): String {
        val address = if (port != Authority.DEFAULT_PORT) "$host:$port" else host
        return if (path.isNotEmpty()) "$address/$path" else address
    }
}
