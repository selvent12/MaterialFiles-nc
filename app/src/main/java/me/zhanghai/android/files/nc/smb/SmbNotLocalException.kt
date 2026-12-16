/*
 * nc fork: an SMB server outside the local network was refused.
 */

package me.zhanghai.android.files.nc.smb

/** Cause of the error thrown when [host] does not resolve to a local-network address. */
class SmbNotLocalException(val host: String) : Exception("Not a local network address: $host")
